package com.enunas.backend.withdrawal;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.Set;

public interface WithdrawalDeclarationRepository extends JpaRepository<WithdrawalDeclaration, Long> {

    Page<WithdrawalDeclaration> findAllByOrderByReceivedAtDescIdDesc(Pageable pageable);

    @Query("SELECT i FROM WithdrawalDeclaration d JOIN d.orderItemIds i WHERE d.orderId = :orderId")
    Set<Long> findWithdrawnItemIds(@Param("orderId") Long orderId);

    @Query("SELECT i FROM WithdrawalDeclaration d JOIN d.orderItemIds i WHERE d.orderId IN :orderIds")
    Set<Long> findWithdrawnItemIdsByOrders(@Param("orderIds") Collection<Long> orderIds);
}
