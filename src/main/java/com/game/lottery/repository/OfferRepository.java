package com.game.lottery.repository;

import com.game.lottery.model.Offer;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface OfferRepository extends JpaRepository<Offer, UUID> {

    /**
     * Offers visible to a user (spec 9.2): active offer of an active network, country filter (null country = only
     * offers without country restriction). Fixed order; call with a {@code PageRequest} without a Sort.
     */
    @Query(value = """
            SELECT o.* FROM lottery.offers o JOIN lottery.advertiser_networks n ON n.id = o.network_id
            WHERE o.active AND n.active
              AND (cardinality(o.country_codes) = 0 OR CAST(:country AS text) = ANY(o.country_codes))
            ORDER BY o.sort_order ASC, o.created_at DESC
            """,
            countQuery = """
            SELECT count(*) FROM lottery.offers o JOIN lottery.advertiser_networks n ON n.id = o.network_id
            WHERE o.active AND n.active
              AND (cardinality(o.country_codes) = 0 OR CAST(:country AS text) = ANY(o.country_codes))
            """,
            nativeQuery = true)
    Page<Offer> findVisible(@Param("country") String country, Pageable pageable);

    boolean existsByNetworkIdAndExternalId(UUID networkId, String externalId);

    /** Admin list of one network's offers, network fetched in the same query (no N+1). */
    @EntityGraph(attributePaths = "network")
    Page<Offer> findByNetworkId(UUID networkId, Pageable pageable);

    /** Admin list of all offers, network fetched in the same query (no N+1). */
    @EntityGraph(attributePaths = "network")
    @Query(value = "select o from Offer o", countQuery = "select count(o) from Offer o")
    Page<Offer> findAllWithNetwork(Pageable pageable);

    /** One offer with its network (click creation, admin update). */
    @EntityGraph(attributePaths = "network")
    @Query("select o from Offer o where o.id = :id")
    Optional<Offer> findWithNetworkById(@Param("id") UUID id);
}
