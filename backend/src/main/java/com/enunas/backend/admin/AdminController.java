package com.enunas.backend.admin;

import com.enunas.backend.admin.dto.AdminProductResponseDto;
import com.enunas.backend.admin.dto.SetPayoutProfileDto;
import com.enunas.backend.admin.dto.SetShippingProfileDto;
import com.enunas.backend.admin.dto.RejectionDto;
import com.enunas.backend.customer.dto.CustomerBrandSpendingDto;
import com.enunas.backend.ledger.ReconciliationService;
import com.enunas.backend.payout.PayoutStatus;
import com.enunas.backend.payout.dto.MarkAsPaidDto;
import com.enunas.backend.payout.dto.PayoutDashboardDto;
import com.enunas.backend.payout.dto.PayoutResponseDto;

import java.util.List;
import com.enunas.backend.brandpartner.BrandPartnerService;
import com.enunas.backend.brandpartner.dto.AdminBrandMasterDataDto;
import com.enunas.backend.brandpartner.dto.BrandPartnerResponseDto;
import com.enunas.backend.customer.CustomerService;
import com.enunas.backend.customer.dto.CustomerResponseDto;
import com.enunas.backend.customer.dto.UpdateCustomerProfileDto;
import com.enunas.backend.order.CancelReason;
import com.enunas.backend.order.OrderItemCancellationService;
import com.enunas.backend.order.OrderService;
import com.enunas.backend.order.OrderCancellationService;
import com.enunas.backend.order.ReturnService;
import com.enunas.backend.order.OrderStatus;
import com.enunas.backend.order.ReceivedBy;
import com.enunas.backend.order.dto.CancelOrderDto;
import com.enunas.backend.order.dto.CancelOrderItemsDto;
import com.enunas.backend.order.dto.OrderResponseDto;
import com.enunas.backend.order.dto.ReconcileItemCancellationDto;
import com.enunas.backend.order.dto.ReconcileOrderCancelDto;
import com.enunas.backend.order.dto.ReturnRequestDto;
import com.enunas.backend.product.dto.UpdateProductDto;
import com.enunas.backend.user.User;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * Single entry point for all admin actions. Admin is identified purely by ROLE_ADMIN —
 * there is no Admin entity. Brand and product moderation logic lives in {@link AdminService};
 * customer and order admin operations delegate to their feature services.
 */
@RestController
@RequestMapping("/admin")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
@Slf4j
public class AdminController {

    private final AdminService adminService;
    private final CustomerService customerService;
    private final OrderService orderService;
    private final OrderCancellationService orderCancellationService;
    private final ReturnService returnService;
    private final BrandPartnerService brandPartnerService;
    private final OrderItemCancellationService orderItemCancellationService;
    private final com.enunas.backend.media.MediaService mediaService;

    // ===== Brand-partner moderation =====

    @GetMapping("/brands")
    public ResponseEntity<Page<BrandPartnerResponseDto>> getAllBrands(
            @PageableDefault(size = 50, sort = "createdAt") Pageable pageable) {
        return ResponseEntity.ok(adminService.getAllBrands(pageable));
    }

    @PostMapping("/brands/{brandId}/approve")
    public ResponseEntity<BrandPartnerResponseDto> approveBrand(@PathVariable Long brandId) {
        return ResponseEntity.ok(adminService.approveBrand(brandId));
    }

    @PostMapping("/brands/{brandId}/verify-vat-id")
    public ResponseEntity<BrandPartnerResponseDto> verifyVatId(@PathVariable Long brandId) {
        return ResponseEntity.ok(adminService.verifyVatId(brandId));
    }

    @PostMapping("/brands/{brandId}/reject")
    public ResponseEntity<BrandPartnerResponseDto> rejectBrand(@PathVariable Long brandId) {
        return ResponseEntity.ok(adminService.rejectBrand(brandId));
    }

    @PostMapping("/brands/{brandId}/suspend")
    public ResponseEntity<BrandPartnerResponseDto> suspendBrand(@PathVariable Long brandId) {
        return ResponseEntity.ok(adminService.suspendBrand(brandId));
    }

    @PatchMapping("/brands/{brandId}/payout-profile")
    public ResponseEntity<BrandPartnerResponseDto> setBrandPayoutProfile(
            @PathVariable Long brandId,
            @Valid @RequestBody SetPayoutProfileDto dto) {
        return ResponseEntity.ok(adminService.setBrandPayoutProfile(brandId, dto.getIban(), dto.getBankAccountHolder()));
    }

    @PatchMapping("/brands/{brandId}/shipping-profile")
    public ResponseEntity<BrandPartnerResponseDto> setBrandShippingProfile(
            @PathVariable Long brandId,
            @Valid @RequestBody SetShippingProfileDto dto) {
        return ResponseEntity.ok(adminService.setBrandShippingProfile(brandId, dto));
    }

    /** Admin edit of a brand's §22f master data (legal name + address + tax IDs only). */
    @PatchMapping("/brands/{brandId}")
    public ResponseEntity<BrandPartnerResponseDto> updateBrandMasterData(
            @PathVariable Long brandId,
            @Valid @RequestBody AdminBrandMasterDataDto dto) {
        return ResponseEntity.ok(brandPartnerService.updateBrandMasterData(brandId, dto));
    }

    // ===== Payouts =====

    @PostMapping("/payouts/generate")
    public ResponseEntity<List<PayoutResponseDto>> generatePayouts() {
        return ResponseEntity.ok(adminService.generatePayouts());
    }

    @GetMapping("/payouts/dashboard")
    public ResponseEntity<PayoutDashboardDto> getPayoutDashboard() {
        return ResponseEntity.ok(adminService.getPayoutDashboard());
    }

    @GetMapping("/payouts")
    public ResponseEntity<Page<PayoutResponseDto>> listPayouts(
            @RequestParam(required = false) PayoutStatus status,
            @PageableDefault(size = 50, sort = "createdAt") Pageable pageable) {
        return ResponseEntity.ok(adminService.listPayouts(status, pageable));
    }

    @GetMapping("/payouts/{payoutId}")
    public ResponseEntity<PayoutResponseDto> getPayoutById(@PathVariable Long payoutId) {
        return ResponseEntity.ok(adminService.getPayoutById(payoutId));
    }

    @PostMapping("/payouts/{payoutId}/approve")
    public ResponseEntity<PayoutResponseDto> approvePayout(
            @PathVariable Long payoutId,
            @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(adminService.approvePayout(payoutId, admin));
    }

    @PostMapping("/payouts/{payoutId}/paid")
    public ResponseEntity<PayoutResponseDto> markPayoutAsPaid(
            @PathVariable Long payoutId,
            @Valid @RequestBody MarkAsPaidDto dto,
            @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(adminService.markPayoutAsPaid(payoutId, dto, admin));
    }

    @PostMapping("/payouts/{payoutId}/cancel")
    public ResponseEntity<PayoutResponseDto> cancelPayout(@PathVariable Long payoutId) {
        return ResponseEntity.ok(adminService.cancelPayout(payoutId));
    }

    // ===== Reconciliation =====

    @GetMapping("/reconciliation")
    public ResponseEntity<List<ReconciliationService.DriftReport>> checkReconciliation() {
        return ResponseEntity.ok(adminService.checkReconciliation());
    }

    @GetMapping("/reconciliation/{brandId}")
    public ResponseEntity<ReconciliationService.DriftReport> checkBrandReconciliation(@PathVariable Long brandId) {
        return ResponseEntity.ok(adminService.checkBrandReconciliation(brandId));
    }

    @PostMapping("/reconciliation/{brandId}/rebuild")
    public ResponseEntity<ReconciliationService.DriftReport> rebuildBrandEconomics(@PathVariable Long brandId) {
        return ResponseEntity.ok(adminService.rebuildBrandEconomics(brandId));
    }

    // ===== Product moderation =====

    @GetMapping("/products")
    public ResponseEntity<Page<AdminProductResponseDto>> getAllProducts(
            @PageableDefault(size = 50, sort = "createdAt") Pageable pageable) {
        return ResponseEntity.ok(adminService.getAllProducts(pageable));
    }

    @PatchMapping("/products/{productId}")
    public ResponseEntity<AdminProductResponseDto> updateProduct(
            @PathVariable Long productId,
            @Valid @RequestBody UpdateProductDto dto) {
        return ResponseEntity.ok(adminService.updateProduct(productId, dto));
    }

    @DeleteMapping("/products/{productId}")
    public ResponseEntity<Void> deleteProduct(@PathVariable Long productId) {
        adminService.deleteProduct(productId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/products/{productId}/videos/{videoId}")
    public ResponseEntity<Void> deleteProductVideo(@PathVariable Long productId, @PathVariable Long videoId) {
        mediaService.deleteVideoAsAdmin(productId, videoId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/products/safety-incomplete")
    public ResponseEntity<List<com.enunas.backend.admin.dto.SafetyIncompleteProductDto>> safetyIncomplete() {
        return ResponseEntity.ok(adminService.safetyIncompleteProducts());
    }

    @PostMapping("/brands/{brandId}/safety-reminder")
    public ResponseEntity<Void> safetyReminder(@PathVariable Long brandId) {
        adminService.sendSafetyReminder(brandId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/products/{productId}/approve")
    public ResponseEntity<AdminProductResponseDto> approveProduct(
            @PathVariable Long productId,
            @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(adminService.approveProduct(productId, admin));
    }

    @PostMapping("/products/{productId}/reject")
    public ResponseEntity<AdminProductResponseDto> rejectProduct(
            @PathVariable Long productId,
            @Valid @RequestBody(required = false) RejectionDto dto,
            @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(adminService.rejectProduct(productId, dto, admin));
    }

    @PostMapping("/products/{productId}/hide")
    public ResponseEntity<AdminProductResponseDto> hideProduct(
            @PathVariable Long productId,
            @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(adminService.hideProduct(productId, admin));
    }

    // ===== Customer management (delegates to CustomerService) =====

    @GetMapping("/customers")
    public ResponseEntity<Page<CustomerResponseDto>> getAllCustomers(
            @PageableDefault(size = 50, sort = "createdAt") Pageable pageable) {
        return ResponseEntity.ok(customerService.getAllCustomers(pageable));
    }

    @GetMapping("/customers/{id}")
    public ResponseEntity<CustomerResponseDto> getCustomerById(@PathVariable Long id) {
        return ResponseEntity.ok(customerService.getCustomerById(id));
    }

    @PatchMapping("/customers/{id}")
    public ResponseEntity<CustomerResponseDto> updateCustomer(
            @PathVariable Long id,
            @Valid @RequestBody UpdateCustomerProfileDto dto) {
        return ResponseEntity.ok(customerService.updateCustomerByAdmin(id, dto));
    }

    @GetMapping("/customers/{id}/brand-spending")
    public ResponseEntity<List<CustomerBrandSpendingDto>> getCustomerBrandSpending(@PathVariable Long id) {
        return ResponseEntity.ok(customerService.getCustomerBrandSpending(id));
    }


    // ===== Order management (delegates to the order services) =====

    @GetMapping("/orders")
    public ResponseEntity<Page<OrderResponseDto>> getAllOrders(
            @PageableDefault(size = 50, sort = "createdAt") Pageable pageable) {
        return ResponseEntity.ok(orderService.getAllOrders(pageable));
    }

    @GetMapping("/orders/{orderId}")
    public ResponseEntity<OrderResponseDto> getOrderById(@PathVariable Long orderId) {
        return ResponseEntity.ok(orderService.getOrderById(orderId));
    }

    @GetMapping("/orders/status/{status}")
    public ResponseEntity<Page<OrderResponseDto>> getOrdersByStatus(
            @PathVariable OrderStatus status,
            @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(orderService.getOrdersByStatus(status, pageable));
    }

    @PatchMapping("/orders/{orderId}/status")
    public ResponseEntity<OrderResponseDto> updateOrderStatus(
            @PathVariable Long orderId,
            @RequestParam OrderStatus status,
            @AuthenticationPrincipal User admin) {
        if (status == OrderStatus.CANCELLED) {
            // DEPRECATED, for removal (callers should use POST /admin/orders/{orderId}/cancel). Cancelling needs a refund, an admin identity and a
            // reason, none of which this endpoint carries — delegate to the real cancel endpoint's
            // service method so the money is right whichever route the caller uses, then remove
            // this branch once callers have migrated to POST /admin/orders/{orderId}/cancel.
            log.warn("DEPRECATED_CANCEL_PATH: order {} cancelled via PATCH status — use POST /admin/orders/{}/cancel",
                    orderId, orderId);
            CancelOrderDto dto = new CancelOrderDto();
            dto.setReason(CancelReason.OTHER);
            dto.setNote("via deprecated PATCH");
            return ResponseEntity.ok(orderCancellationService.cancelOrder(orderId, dto, admin));
        }
        return ResponseEntity.ok(orderService.updateOrderStatus(orderId, status));
    }

    @PostMapping("/orders/{orderId}/cancel")
    public ResponseEntity<OrderResponseDto> cancelOrder(
            @PathVariable Long orderId,
            @Valid @RequestBody CancelOrderDto dto,
            @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(orderCancellationService.cancelOrder(orderId, dto, admin));
    }

    @PostMapping("/orders/{orderId}/cancel/reconcile")
    public ResponseEntity<OrderResponseDto> reconcileOrderCancel(
            @PathVariable Long orderId,
            @Valid @RequestBody ReconcileOrderCancelDto dto,
            @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(orderCancellationService.reconcileCancel(orderId, dto, admin));
    }

    @PostMapping("/orders/{orderId}/cancel-items")
    public ResponseEntity<OrderResponseDto> cancelOrderItems(
            @PathVariable Long orderId,
            @Valid @RequestBody CancelOrderItemsDto dto,
            @AuthenticationPrincipal User admin) {
        orderItemCancellationService.cancelItems(orderId, dto, admin);
        return ResponseEntity.ok(orderService.getOrderById(orderId));
    }

    @PostMapping("/orders/{orderId}/cancel-items/reconcile")
    public ResponseEntity<OrderResponseDto> reconcileItemCancellation(
            @PathVariable Long orderId,
            @Valid @RequestBody ReconcileItemCancellationDto dto,
            @AuthenticationPrincipal User admin) {
        orderItemCancellationService.reconcile(orderId, dto, admin);
        return ResponseEntity.ok(orderService.getOrderById(orderId));
    }

    // ===== Returns — addressed per brand. An order spanning several brands has one return per
    // brand, each with its own destination, stock restore and refund. =====

    /**
     * Goodwill return, initiated by an admin rather than the customer — bypasses the 14-day
     * Widerruf window that {@code POST /orders/{orderId}/return} enforces. Same split/merge
     * behaviour otherwise.
     */
    @PostMapping("/orders/{orderId}/return")
    public ResponseEntity<OrderResponseDto> adminRequestReturn(
            @PathVariable Long orderId,
            @Valid @RequestBody ReturnRequestDto dto,
            @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(returnService.adminRequestReturn(orderId, dto, admin));
    }

    @PostMapping("/returns/{returnNumber}/approve")
    public ResponseEntity<OrderResponseDto> approveReturn(@PathVariable String returnNumber) {
        return ResponseEntity.ok(returnService.approveReturn(returnNumber));
    }

    @PostMapping("/returns/{returnNumber}/receive")
    public ResponseEntity<OrderResponseDto> receiveReturn(@PathVariable String returnNumber,
                                                          @AuthenticationPrincipal User admin) {
        return ResponseEntity.ok(returnService.receiveReturn(returnNumber, ReceivedBy.ADMIN, admin));
    }

    // ===== Deprecated order-scoped aliases. Kept so existing callers keep working while they move
    // to /admin/returns/{returnNumber}. They resolve only when the order has exactly ONE return;
    // on a multi-brand order they return 409 rather than guess which brand the admin meant. =====

    @Deprecated
    @PostMapping("/orders/{orderId}/return/approve")
    public ResponseEntity<OrderResponseDto> approveReturnByOrder(@PathVariable Long orderId) {
        return ResponseEntity.ok(returnService.approveReturnByOrder(orderId));
    }

    @Deprecated
    @PostMapping("/orders/{orderId}/return/receive")
    public ResponseEntity<OrderResponseDto> receiveReturnByOrder(@PathVariable Long orderId) {
        return ResponseEntity.ok(returnService.receiveReturnByOrder(orderId));
    }
}
