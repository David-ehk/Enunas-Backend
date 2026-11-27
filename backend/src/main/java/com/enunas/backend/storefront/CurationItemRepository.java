package com.enunas.backend.storefront;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface CurationItemRepository extends JpaRepository<CurationItem, CurationItem.Key> {

    List<CurationItem> findAllByOrderBySectionAscPositionAsc();

    @Modifying
    @Query("delete from CurationItem i where i.section <> :section")
    void deleteAllExceptSection(String section);

    /** Makes concurrent replace-all saves take turns (held until commit). Reads are not blocked. */
    @Modifying
    @Query(value = "LOCK TABLE storefront_curation_items IN EXCLUSIVE MODE", nativeQuery = true)
    void lockForReplace();
}
