package com.enunas.backend.brandpartner;

import com.enunas.backend.user.User;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface BrandPartnerRepository extends JpaRepository<BrandPartner, Long> {

    /**
     * For every change of a brand's status, VAT ID or master data, as the first load of the brand in
     * the request: two of them run one after the other, and the second one sees what the first wrote.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM BrandPartner b WHERE b.id = :id")
    Optional<BrandPartner> findByIdWithLock(@Param("id") Long id);

    /** The same lock for the brand's own route. It loads no entity: read the brand after it. */
    @Query(value = "SELECT id FROM brand_partners WHERE user_id = :userId FOR NO KEY UPDATE", nativeQuery = true)
    Long lockRowOfUser(@Param("userId") Long userId);

    Optional<BrandPartner> findByUser(User user);

    default BrandPartner requireByUser(User user) {
        return findByUser(user).orElseThrow(
                () -> new IllegalStateException("No BrandPartner profile found for user: " + user.getEmail()));
    }

    Optional<BrandPartner> findByBrandName(String brandName);

    boolean existsByBrandName(String brandName);

    Optional<BrandPartner> findBySlug(String slug);

    boolean existsBySlug(String slug);

    Optional<BrandPartner> findBySlugAndStatus(String slug, BrandStatus status);

    List<BrandPartner> findByIdInAndStatus(java.util.Collection<Long> ids, BrandStatus status);

    Page<BrandPartner> findAll(Pageable pageable);
    List<BrandPartner> findByStatus(BrandStatus status);
}
