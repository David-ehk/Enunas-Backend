package com.enunas.backend.sizechart;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface SizeChartRepository extends JpaRepository<SizeChart, Long> {

    List<SizeChart> findByBrandIdOrderByNameAscIdAsc(Long brandId);

    Optional<SizeChart> findByIdAndBrandId(Long id, Long brandId);

    Optional<SizeChart> findByBrandIdAndGenderAndKindAndDefaultChartTrue(Long brandId, SizeChartGender gender,
                                                                       GarmentKind kind);

    Page<SizeChart> findByBrandId(Long brandId, Pageable pageable);

    /** Every product counts, archived ones too: the foreign key does not care about status. */
    @Query(value = "SELECT COUNT(*) FROM products WHERE size_chart_id = :id", nativeQuery = true)
    long countProductsUsing(@Param("id") Long id);
}
