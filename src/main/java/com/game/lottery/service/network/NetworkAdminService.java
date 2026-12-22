package com.game.lottery.service.network;

import com.game.lottery.config.NetworksProperties;
import com.game.lottery.config.PointsProperties;
import com.game.lottery.dto.admin.AdminNetworkDto;
import com.game.lottery.dto.admin.CreateNetworkRequest;
import com.game.lottery.dto.admin.NetworkStatsDto;
import com.game.lottery.dto.admin.UpdateNetworkRequest;
import com.game.lottery.enums.AdminAuditAction;
import com.game.lottery.enums.GenericSignatureMode;
import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.enums.NetworkPostbackMode;
import com.game.lottery.exception.InvalidRequestException;
import com.game.lottery.exception.NetworkAlreadyExistsException;
import com.game.lottery.exception.NetworkNotFoundException;
import com.game.lottery.mapper.NetworkMapper;
import com.game.lottery.model.AdvertiserNetwork;
import com.game.lottery.model.GenericPostbackConfig;
import com.game.lottery.persistence.PgErrors;
import com.game.lottery.repository.AdvertiserNetworkRepository;
import com.game.lottery.security.ratelimit.PostbackSourceAllowlist;
import com.game.lottery.service.audit.AdminAuditService;
import com.game.lottery.service.postback.IpAllowlist;
import com.game.lottery.service.postback.adapter.CpxResearchPostbackAdapter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Admin CRUD of advertiser networks (spec 9.2) with all validation rules, the audit log and the postback source
 * allowlist reload after every save. Margin, hold and cap changes apply to future conversions only (they are
 * snapshotted on each conversion).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NetworkAdminService {

    static final String ENTITY_TYPE = "NETWORK";
    static final String POSTBACK_PATH = "/api/public/postback/";
    static final int MAX_HOLD_DAYS = 180;
    static final int MONEY_SCALE = 4;
    /** {@code DECIMAL(19,4)}: at most 15 integer digits. */
    static final int MAX_PAYOUT_INTEGER_DIGITS = 15;
    static final int MAX_NAME_LENGTH = 120;
    static final int MAX_STATUS_VALUE_LENGTH = 64;

    private static final Pattern CODE = Pattern.compile("^[a-z0-9]{2,32}$");
    private static final Pattern PARAM_NAME = Pattern.compile("^[A-Za-z0-9_]{1,64}$");
    private static final String CONSTRAINT_CODE = "uk_advertiser_networks_code";
    private static final String CONSTRAINT_SECRET_REF = "uk_advertiser_networks_secret_ref";

    private final AdvertiserNetworkRepository networkRepository;
    private final NetworkStatsQuery networkStatsQuery;
    private final NetworkSecretResolver secretResolver;
    private final NetworkMapper networkMapper;
    private final AdminAuditService adminAuditService;
    private final PostbackSourceAllowlist postbackSourceAllowlist;
    private final PointsProperties pointsProperties;
    private final NetworksProperties networksProperties;

    /** All networks ordered by code, with their 90-day stats (one grouped query). */
    @Transactional(readOnly = true)
    public List<AdminNetworkDto> list() {
        List<AdvertiserNetwork> networks = networkRepository.findAllByOrderByCodeAsc();
        Map<UUID, NetworkStatsDto> stats = networkStatsQuery.statsFor(networks.stream().map(AdvertiserNetwork::getId)
                .toList());
        return networks.stream().map(network -> toDto(network, stats.get(network.getId()))).toList();
    }

    @Transactional
    public AdminNetworkDto create(CreateNetworkRequest request) {
        String code = request.code() == null ? null : request.code().trim();
        if (code == null || !CODE.matcher(code).matches()) {
            throw new InvalidRequestException("code must match ^[a-z0-9]{2,32}$");
        }
        ValidatedSettings settings = validate(request.adapterType(), request.name(), request.secretRef(),
                request.allowedIps(), request.payoutCurrency(), request.platformMargin(), request.holdDays(),
                request.maxPayoutPerConversion(), request.postbackMode(), request.postbackConfig());
        if (networkRepository.existsByCode(code)) {
            throw new NetworkAlreadyExistsException("A network with code '" + code + "' already exists");
        }
        if (networkRepository.existsBySecretRef(settings.secretRef())) {
            throw new InvalidRequestException("secretRef is already used by another network");
        }

        AdvertiserNetwork network = AdvertiserNetwork.builder()
                .code(code)
                .adapterType(request.adapterType())
                .build();
        settings.applyTo(network, Boolean.TRUE.equals(request.active()));
        network = saveAndFlush(network);

        adminAuditService.record(AdminAuditAction.NETWORK_CREATE, ENTITY_TYPE, network.getId(), null,
                NetworkAuditSnapshot.of(network), null);
        reloadAllowlistAfterCommit();
        log.info("Network created networkId={} code={} adapterType={}", network.getId(), code,
                network.getAdapterType());
        return toDto(network, statsOf(network));
    }

    @Transactional
    public AdminNetworkDto update(UUID id, UpdateNetworkRequest request) {
        AdvertiserNetwork network = networkRepository.findById(id)
                .orElseThrow(() -> new NetworkNotFoundException("Network not found: " + id));
        ValidatedSettings settings = validate(network.getAdapterType(), request.name(), request.secretRef(),
                request.allowedIps(), request.payoutCurrency(), request.platformMargin(), request.holdDays(),
                request.maxPayoutPerConversion(), request.postbackMode(), request.postbackConfig());
        if (!settings.secretRef().equals(network.getSecretRef())
                && networkRepository.existsBySecretRefAndIdNot(settings.secretRef(), id)) {
            throw new InvalidRequestException("secretRef is already used by another network");
        }

        NetworkAuditSnapshot before = NetworkAuditSnapshot.of(network);
        settings.applyTo(network, Boolean.TRUE.equals(request.active()));
        network = saveAndFlush(network);

        adminAuditService.record(AdminAuditAction.NETWORK_UPDATE, ENTITY_TYPE, network.getId(), before,
                NetworkAuditSnapshot.of(network), null);
        reloadAllowlistAfterCommit();
        log.info("Network updated networkId={} code={} postbackMode={}", network.getId(), network.getCode(),
                network.getPostbackMode());
        return toDto(network, statsOf(network));
    }

    // -------------------------------------------------------------------------------------------------------------
    // Validation (spec 9.2 "Network validation", 5.4 postback_config)
    // -------------------------------------------------------------------------------------------------------------

    private ValidatedSettings validate(NetworkAdapterType adapterType, String rawName, String rawSecretRef,
            List<String> rawAllowedIps, String payoutCurrency, BigDecimal rawMargin, Integer holdDays,
            BigDecimal rawMaxPayout, NetworkPostbackMode postbackMode, GenericPostbackConfig rawConfig) {
        if (adapterType == null) {
            throw new InvalidRequestException("adapterType is required");
        }
        String name = rawName == null ? "" : rawName.trim();
        if (name.isEmpty() || name.length() > MAX_NAME_LENGTH) {
            throw new InvalidRequestException("name must be 1-" + MAX_NAME_LENGTH + " characters");
        }
        String secretRef = rawSecretRef == null ? null : rawSecretRef.trim();
        if (secretRef == null || !CODE.matcher(secretRef).matches()) {
            throw new InvalidRequestException("secretRef must match ^[a-z0-9]{2,32}$");
        }
        if (payoutCurrency == null || !pointsProperties.getPointsPerUnit().containsKey(payoutCurrency)) {
            throw new InvalidRequestException("payoutCurrency must be one of " + pointsProperties.getPointsPerUnit()
                    .keySet());
        }
        if (rawMargin == null) {
            throw new InvalidRequestException("platformMargin is required");
        }
        BigDecimal margin = rawMargin.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        if (margin.compareTo(pointsProperties.getMinMargin()) < 0
                || margin.compareTo(pointsProperties.getMaxMargin()) > 0) {
            throw new InvalidRequestException("platformMargin must be between " + pointsProperties.getMinMargin()
                    + " and " + pointsProperties.getMaxMargin());
        }
        if (rawMaxPayout == null) {
            throw new InvalidRequestException("maxPayoutPerConversion is required");
        }
        BigDecimal maxPayout = rawMaxPayout.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        if (maxPayout.signum() <= 0 || maxPayout.precision() - maxPayout.scale() > MAX_PAYOUT_INTEGER_DIGITS) {
            throw new InvalidRequestException("maxPayoutPerConversion must be > 0 and fit DECIMAL(19,4)");
        }
        if (holdDays == null || holdDays < pointsProperties.getMinHoldDays() || holdDays > MAX_HOLD_DAYS) {
            throw new InvalidRequestException("holdDays must be between " + pointsProperties.getMinHoldDays()
                    + " and " + MAX_HOLD_DAYS);
        }
        if (postbackMode == null) {
            throw new InvalidRequestException("postbackMode is required");
        }
        List<String> allowedIps = validateAllowedIps(rawAllowedIps);

        GenericPostbackConfig config;
        if (adapterType == NetworkAdapterType.GENERIC) {
            if (rawConfig == null) {
                throw new InvalidRequestException("postbackConfig is required for GENERIC networks");
            }
            config = validateConfig(rawConfig);
            if (config.signatureMode() == GenericSignatureMode.TOKEN && allowedIps.isEmpty()) {
                throw new InvalidRequestException("signatureMode TOKEN requires a non-empty allowedIps list");
            }
        } else {
            if (rawConfig != null) {
                throw new InvalidRequestException("postbackConfig must be null for " + adapterType + " networks");
            }
            config = null;
        }
        // CPX signs only the transaction id: without the source check anyone holding one valid pair could set amounts
        if (adapterType == NetworkAdapterType.CPX_RESEARCH && allowedIps.isEmpty()) {
            throw new InvalidRequestException("CPX_RESEARCH networks require a non-empty allowedIps list");
        }
        return new ValidatedSettings(name, secretRef, allowedIps, payoutCurrency, margin, holdDays, maxPayout,
                postbackMode, config);
    }

    private List<String> validateAllowedIps(List<String> rawAllowedIps) {
        if (rawAllowedIps == null) {
            return List.of();
        }
        int minIpv4Prefix = networksProperties.getMinAllowedIpv4Prefix();
        int minIpv6Prefix = networksProperties.getMinAllowedIpv6Prefix();
        Set<String> result = new LinkedHashSet<>();
        for (String raw : rawAllowedIps) {
            String entry = raw == null ? "" : raw.trim();
            // Literal check first: IpAddressMatcher alone would resolve host names
            if (!IpAllowlist.isLiteralIpOrCidr(entry)) {
                throw new InvalidRequestException("allowedIps entry is not a literal IP address or CIDR: '" + entry
                        + "'");
            }
            // A /0-style range would satisfy "TOKEN needs an allowlist" on paper while allowing every source
            if (IpAllowlist.isBroaderThan(entry, minIpv4Prefix, minIpv6Prefix)) {
                throw new InvalidRequestException("allowedIps entry '" + entry + "' is too broad: the prefix must be"
                        + " at least /" + minIpv4Prefix + " for IPv4 and /" + minIpv6Prefix + " for IPv6");
            }
            result.add(entry);
        }
        return List.copyOf(result);
    }

    private static GenericPostbackConfig validateConfig(GenericPostbackConfig config) {
        requireParam("clickIdParam", config.clickIdParam(), true);
        requireParam("txnIdParam", config.txnIdParam(), true);
        requireParam("payoutParam", config.payoutParam(), false);
        requireParam("currencyParam", config.currencyParam(), false);
        requireParam("statusParam", config.statusParam(), false);
        requireParam("signatureParam", config.signatureParam(), true);
        if (config.signatureMode() == null) {
            throw new InvalidRequestException("postbackConfig.signatureMode is required (TOKEN or HMAC_SHA256)");
        }
        Set<String> names = new HashSet<>();
        for (String param : new String[] { config.clickIdParam(), config.txnIdParam(), config.payoutParam(),
                config.currencyParam(), config.statusParam(), config.signatureParam() }) {
            if (param != null && !names.add(param)) {
                throw new InvalidRequestException("postbackConfig parameter names must be pairwise distinct: '"
                        + param + "'");
            }
        }
        List<String> approved = statusValues("approvedValues", config.approvedValues());
        List<String> pending = statusValues("pendingValues", config.pendingValues());
        List<String> reversed = statusValues("reversedValues", config.reversedValues());
        if (config.statusParam() != null) {
            if (approved.isEmpty()) {
                throw new InvalidRequestException("postbackConfig.approvedValues must not be empty when statusParam"
                        + " is set");
            }
            Set<String> seen = new HashSet<>();
            for (List<String> values : List.of(approved, pending, reversed)) {
                for (String value : values) {
                    if (!seen.add(value.toLowerCase(Locale.ROOT))) {
                        throw new InvalidRequestException("postbackConfig status value '" + value
                                + "' is listed more than once");
                    }
                }
            }
        }
        List<String> redact = new ArrayList<>();
        if (config.redactParams() != null) {
            for (String param : config.redactParams()) {
                requireParam("redactParams", param, true);
                redact.add(param);
            }
        }
        return new GenericPostbackConfig(config.clickIdParam(), config.txnIdParam(), config.payoutParam(),
                config.currencyParam(), config.statusParam(), approved, pending, reversed, config.signatureMode(),
                config.signatureParam(), List.copyOf(redact));
    }

    private static void requireParam(String field, String value, boolean required) {
        if (value == null) {
            if (required) {
                throw new InvalidRequestException("postbackConfig." + field + " is required");
            }
            return;
        }
        if (!PARAM_NAME.matcher(value).matches()) {
            throw new InvalidRequestException("postbackConfig." + field + " must match ^[A-Za-z0-9_]{1,64}$");
        }
    }

    private static List<String> statusValues(String field, List<String> values) {
        if (values == null) {
            return List.of();
        }
        List<String> result = new ArrayList<>(values.size());
        for (String value : values) {
            String trimmed = value == null ? "" : value.trim();
            if (trimmed.isEmpty() || trimmed.length() > MAX_STATUS_VALUE_LENGTH) {
                throw new InvalidRequestException("postbackConfig." + field + " values must be 1-"
                        + MAX_STATUS_VALUE_LENGTH + " characters");
            }
            result.add(trimmed);
        }
        return List.copyOf(result);
    }

    // -------------------------------------------------------------------------------------------------------------
    // Persistence helpers and DTO assembly
    // -------------------------------------------------------------------------------------------------------------

    private AdvertiserNetwork saveAndFlush(AdvertiserNetwork network) {
        try {
            return networkRepository.saveAndFlush(network);
        } catch (DataIntegrityViolationException ex) {
            if (PgErrors.isUniqueViolation(ex, CONSTRAINT_CODE)) {
                throw new NetworkAlreadyExistsException("A network with code '" + network.getCode()
                        + "' already exists");
            }
            if (PgErrors.isUniqueViolation(ex, CONSTRAINT_SECRET_REF)) {
                throw new InvalidRequestException("secretRef is already used by another network");
            }
            throw ex;
        }
    }

    private void reloadAllowlistAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    postbackSourceAllowlist.reload();
                }
            });
        } else {
            postbackSourceAllowlist.reload();
        }
    }

    private NetworkStatsDto statsOf(AdvertiserNetwork network) {
        return networkStatsQuery.statsFor(List.of(network.getId())).get(network.getId());
    }

    private AdminNetworkDto toDto(AdvertiserNetwork network, NetworkStatsDto stats) {
        String postbackUrl = postbackUrl(network.getCode());
        return networkMapper.toDto(network, Objects.requireNonNullElse(stats, NetworkStatsQuery.EMPTY),
                secretResolver.isConfigured(network.getSecretRef()), postbackUrl,
                postbackUrlExample(postbackUrl, network));
    }

    String postbackUrl(String code) {
        String base = networksProperties.getPublicBaseUrl();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + POSTBACK_PATH + code;
    }

    /**
     * CPX_RESEARCH: the URL to paste into the CPX publisher portal. BITLABS: none ({@code null}), its parameters are
     * set up in the BitLabs dashboard. GENERIC (spec 9.2):
     * {@code {postbackUrl}?{click}={CLICK_ID}&{txn}={TXN_ID}[&...]&{sig}=} followed by the secret placeholder (TOKEN)
     * or a description of the HMAC (HMAC_SHA256).
     */
    static String postbackUrlExample(String postbackUrl, AdvertiserNetwork network) {
        if (network.getAdapterType() == NetworkAdapterType.CPX_RESEARCH) {
            return postbackUrl + "?" + CpxResearchPostbackAdapter.QUERY_TEMPLATE;
        }
        GenericPostbackConfig config = network.getPostbackConfig();
        if (network.getAdapterType() != NetworkAdapterType.GENERIC || config == null) {
            return null;
        }
        StringBuilder url = new StringBuilder(postbackUrl)
                .append('?').append(config.clickIdParam()).append("={CLICK_ID}")
                .append('&').append(config.txnIdParam()).append("={TXN_ID}");
        if (config.payoutParam() != null) {
            url.append('&').append(config.payoutParam()).append("={PAYOUT}");
        }
        if (config.currencyParam() != null) {
            url.append('&').append(config.currencyParam()).append("={CURRENCY}");
        }
        if (config.statusParam() != null) {
            url.append('&').append(config.statusParam()).append("={STATUS}");
        }
        url.append('&').append(config.signatureParam()).append('=');
        if (config.signatureMode() == GenericSignatureMode.TOKEN) {
            url.append("<APP_NETWORKS_SECRETS_").append(network.getSecretRef().toUpperCase(Locale.ROOT)).append('>');
        } else {
            url.append("<hex HMAC-SHA256 of everything before this parameter>");
        }
        return url.toString();
    }

    /** Validated, normalized settings shared by create and update. */
    private record ValidatedSettings(String name, String secretRef, List<String> allowedIps, String payoutCurrency,
            BigDecimal platformMargin, int holdDays, BigDecimal maxPayoutPerConversion,
            NetworkPostbackMode postbackMode, GenericPostbackConfig postbackConfig) {

        void applyTo(AdvertiserNetwork network, boolean active) {
            network.setName(name);
            network.setSecretRef(secretRef);
            network.setAllowedIps(new ArrayList<>(allowedIps));
            network.setPayoutCurrency(payoutCurrency);
            network.setPlatformMargin(platformMargin);
            network.setHoldDays(holdDays);
            network.setMaxPayoutPerConversion(maxPayoutPerConversion);
            network.setPostbackMode(postbackMode);
            network.setActive(active);
            network.setPostbackConfig(postbackConfig);
        }
    }
}
