package com.enunas.backend.upsell;

import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/orders/{orderNumber}/upsell-offer")
@RequiredArgsConstructor
@PreAuthorize("hasRole('CUSTOMER')")
public class UpsellOfferController {

    private final UpsellOfferService upsellOfferService;

    /** Idempotent: the first call rolls, every later call returns that same result. */
    @PostMapping
    public UpsellOfferResponseDto roll(@PathVariable String orderNumber, @AuthenticationPrincipal User buyer) {
        return upsellOfferService.roll(orderNumber, buyer);
    }

    /** The existing roll (404 if never rolled) — so a reload continues the countdown. */
    @GetMapping
    public UpsellOfferResponseDto get(@PathVariable String orderNumber, @AuthenticationPrincipal User buyer) {
        return upsellOfferService.get(orderNumber, buyer);
    }
}
