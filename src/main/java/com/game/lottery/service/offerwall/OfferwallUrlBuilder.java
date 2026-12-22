package com.game.lottery.service.offerwall;

import com.game.lottery.enums.NetworkAdapterType;
import com.game.lottery.model.AdvertiserNetwork;

/** Builds the per-user iframe URL of one offerwall provider (spec 7.4). Users see the providers in bean order. */
public interface OfferwallUrlBuilder {

    /** Provider id in the API ({@code GET /api/v1/offerwall/{provider}}). */
    String provider();

    NetworkAdapterType adapterType();

    /** Code of the advertiser network that receives the provider's postbacks. */
    String networkCode();

    /** {@code true} when the provider is enabled and has its public settings (app token or app id). */
    boolean isConfigured();

    /** {@code true} when {@code network} can serve this provider. */
    default boolean supports(AdvertiserNetwork network) {
        return network.getAdapterType() == adapterType();
    }

    /** The iframe URL. Never contains the user id, user name or e-mail, only the pseudonymous uid. */
    String build(String externalUid, AdvertiserNetwork network);
}
