package com.enunas.backend.product.productlisting;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ListingPricePointRepository extends JpaRepository<ListingPricePoint, Long> {

    List<ListingPricePoint> findByListingIdOrderByValidFromAscIdAsc(Long listingId);
}
