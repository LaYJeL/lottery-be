package com.game.lottery.service.network;

import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * The two CPX Research hashes, which share one formula and one secret: {@code md5(value + "-" + app secure hash)}.
 * The iframe URL signs the user id, a postback signs only the {@code trans_id}.
 * <p>
 * Users can read the iframe hash of their own id in the page. Without a separation that hash would also be a valid
 * postback signature for {@code trans_id = <own user id>}. User ids sent to CPX therefore carry
 * {@link #USER_ID_PREFIX}, and a {@code trans_id} with that prefix is never accepted ({@link #isUserId}).
 */
public final class CpxResearchProtocol {

    static final String USER_ID_PREFIX = "lp-";
    private static final String SEPARATOR = "-";

    private CpxResearchProtocol() {
    }

    /** Lowercase hex {@code md5(value-secret)}. */
    public static String hash(String value, String secret) {
        return DigestUtils.md5DigestAsHex((value + SEPARATOR + secret).getBytes(StandardCharsets.UTF_8));
    }

    /** The {@code ext_user_id} sent to CPX for an offerwall uid. */
    public static String toUserId(String externalUid) {
        return USER_ID_PREFIX + externalUid;
    }

    /** The offerwall uid of a {@code user_id} received from CPX, empty when it is not one of ours. */
    public static Optional<String> toExternalUid(String userId) {
        return isUserId(userId) ? Optional.of(userId.substring(USER_ID_PREFIX.length())) : Optional.empty();
    }

    public static boolean isUserId(String value) {
        return value != null && value.startsWith(USER_ID_PREFIX);
    }
}
