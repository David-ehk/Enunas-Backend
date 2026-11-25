package com.enunas.backend.storefront;

import com.enunas.backend.storefront.dto.CurationData;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/admin/storefront")
@RequiredArgsConstructor
public class AdminStorefrontController {

    private final CurationService curationService;

    @GetMapping("/curation")
    public CurationData get() {
        return curationService.get();
    }

    @PutMapping("/curation")
    public CurationData replace(@RequestBody CurationData data) {
        return curationService.replace(data);
    }
}
