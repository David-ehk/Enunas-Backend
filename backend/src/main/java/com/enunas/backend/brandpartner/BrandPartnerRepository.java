package com.enunas.backend.brandpartner;

import com.enunas.backend.user.User;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

@Repository
public interface BrandPartnerRepository extends JpaRepository<BrandPartner, Long> {

    /**
     * How long a request waits for a locked brand, in milliseconds. A normal save is done long before
     * that; a tax office check can hold the row for 15 seconds, and every waiting request holds a
     * database connection of the shared pool.
     */
    String LOCK_WAIT_MILLIS = "3000";

    /**
     * For every change of a brand's status, VAT ID or master data, as the first load of the brand in
     * the request: two of them run one after the other, and the second one sees what the first wrote.
     * Answers 409 when the brand stays locked.
     */
    default Optional<BrandPartner> findByIdWithLock(Long id) {
        return orBusy(() -> lockById(id));
    }

    /** The same lock for the brand's own route: read the brand after it. */
    default void lockRowOfUser(Long userId) {
        orBusy(() -> lockByUserId(userId));
    }

    /** Only for {@link #findByIdWithLock}, which turns the end of the wait into an answer. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = LOCK_WAIT_MILLIS))
    @Query("SELECT b FROM BrandPartner b WHERE b.id = :id")
    Optional<BrandPartner> lockById(@Param("id") Long id);

    /** Only for {@link #lockRowOfUser}. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = LOCK_WAIT_MILLIS))
    @Query("SELECT b FROM BrandPartner b WHERE b.user.id = :userId")
    Optional<BrandPartner> lockByUserId(@Param("userId") Long userId);

    /** Handled here and not in GlobalExceptionHandler, so that other locks (orders, products) answer as before. */
    private static <T> T orBusy(Supplier<T> lockedRead) {
        try {
            return lockedRead.get();
        } catch (PessimisticLockingFailureException e) {
            // Not an IllegalStateException: Spring Data would turn that into another type and the answer into a 500.
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Diese Marke wird gerade geändert. Bitte versuche es in einem Moment noch einmal.", e);
        }
    }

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
