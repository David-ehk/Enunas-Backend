package com.enunas.backend.business.recurring;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface RecurringCostRepository extends JpaRepository<RecurringCost, Long> {

    @Query("select min(r.firstMonth) from RecurringCost r where r.active = true")
    java.time.LocalDate firstMonth();

    @Query("select trim(r.supplier) from RecurringCost r")
    List<String> suppliers();
}
