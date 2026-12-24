package com.enunas.backend.product.productvariant;

import com.enunas.backend.exception.ProductNotFoundException;
import com.enunas.backend.product.Product;
import com.enunas.backend.product.ProductRepository;
import com.enunas.backend.product.ProductVisibility;
import com.enunas.backend.product.dto.ProductVariantDto;
import com.enunas.backend.product.dto.ProductVariantResponseDto;
import com.enunas.backend.product.dto.UpdateProductVariantDto;
import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.List;

@Service
@RequiredArgsConstructor
public class ProductVariantService {

    private static final String SKU_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ProductVariantRepository variantRepository;
    private final ProductColorRepository productColorRepository;
    private final ProductRepository productRepository;
    private final ProductVisibility productVisibility;

    @Transactional
    public ProductVariantResponseDto addVariant(Long productId, ProductVariantDto dto, User creator) {
        Product product = findProductAndVerifyOwnership(productId, creator);

        ProductColor productColor = findOrCreateColor(product, dto.getColor(), dto.getColorFamily());

        if (variantRepository.existsByProductColorIdAndSize(productColor.getId(), dto.getSize())) {
            throw new IllegalArgumentException(
                "Variant already exists for color '" + dto.getColor() + "' and size '" + dto.getSize() + "'");
        }

        ProductVariant variant = ProductVariant.builder()
                .productColor(productColor)
                .size(dto.getSize())
                .stockQuantity(dto.getStockQuantity())
                .weightGrams(dto.getWeightGrams())
                .product(product)
                .build();

        return ProductVariantResponseDto.from(variantRepository.save(variant));
    }

    /** Carries live stock, so gated like the product; empty when the viewer may not see it. */
    @Transactional(readOnly = true)
    public List<ProductVariantResponseDto> getVariants(Long productId, User viewer) {
        if (!productVisibility.isVisibleTo(productId, viewer)) return List.of();
        return variantRepository.findByProductId(productId).stream()
                .map(ProductVariantResponseDto::from)
                .toList();
    }

    @Transactional
    public ProductVariantResponseDto updateVariant(Long productId, Long variantId, UpdateProductVariantDto dto, User creator) {
        Product product = findProductAndVerifyOwnership(productId, creator);
        ProductVariant variant = findInProduct(productId, variantId);

        String targetColor = dto.getColor() != null ? dto.getColor() : variant.getColor();
        String targetSize  = dto.getSize()  != null ? dto.getSize()  : variant.getSize();

        boolean colorChanged = dto.getColor() != null && !dto.getColor().equals(variant.getColor());
        boolean sizeChanged  = dto.getSize()  != null && !dto.getSize().equals(variant.getSize());

        if (colorChanged || sizeChanged) {
            ProductColor targetColor_ = colorChanged
                    ? findOrCreateColor(product, dto.getColor(), dto.getColorFamily() != null ? dto.getColorFamily() : variant.getColorFamily())
                    : variant.getProductColor();

            if (variantRepository.existsByProductColorIdAndSizeExcluding(
                    targetColor_.getId(), targetSize, variantId)) {
                throw new IllegalArgumentException(
                    "Variant already exists for color '" + targetColor + "' and size '" + targetSize + "'");
            }

            if (colorChanged) variant.setProductColor(targetColor_);
        }

        if (dto.getColorFamily() != null && !colorChanged
                && !dto.getColorFamily().equals(variant.getColorFamily())) {
            variant.getProductColor().setColorFamily(dto.getColorFamily());
        }

        if (dto.getSize()          != null) variant.setSize(dto.getSize());
        if (dto.getStockQuantity() != null) variant.setStockQuantity(dto.getStockQuantity());
        if (dto.getWeightGrams()   != null) variant.setWeightGrams(dto.getWeightGrams());

        return ProductVariantResponseDto.from(variantRepository.save(variant));
    }

    @Transactional
    public void deleteVariant(Long productId, Long variantId, User creator) {
        findProductAndVerifyOwnership(productId, creator);
        variantRepository.delete(findInProduct(productId, variantId));
    }

    // ===== Internal =====

    private ProductColor findOrCreateColor(Product product, String color, ColorFamily colorFamily) {
        return productColorRepository
                .findByProductIdAndColor(product.getId(), color)
                .orElseGet(() -> productColorRepository.save(
                    ProductColor.builder()
                        .sku(generateUniqueSku())
                        .color(color)
                        .colorFamily(colorFamily)
                        .product(product)
                        .build()));
    }

    private Product findProductAndVerifyOwnership(Long productId, User creator) {
        Product product = productRepository.findById(productId)
                .orElseThrow(() -> new ProductNotFoundException("Product not found with id: " + productId));
        if (!product.getCreator().getId().equals(creator.getId())) {
            throw new SecurityException("You do not own this product");
        }
        return product;
    }

    /** Owning {@code productId} says nothing about the variant id in the same URL — check both. */
    private ProductVariant findInProduct(Long productId, Long variantId) {
        ProductVariant variant = variantRepository.findById(variantId)
                .orElseThrow(() -> new ProductNotFoundException("Variant not found with id: " + variantId));
        if (!variant.getProduct().getId().equals(productId)) {
            throw new SecurityException("Variant does not belong to this product");
        }
        return variant;
    }

    public String generateUniqueSku() {
        String sku;
        do {
            sku = randomSku();
        } while (productColorRepository.existsBySku(sku));
        return sku;
    }

    private static String randomSku() {
        StringBuilder sb = new StringBuilder(8);
        for (int i = 0; i < 8; i++) {
            sb.append(SKU_CHARS.charAt(RANDOM.nextInt(SKU_CHARS.length())));
        }
        return sb.toString();
    }
}
