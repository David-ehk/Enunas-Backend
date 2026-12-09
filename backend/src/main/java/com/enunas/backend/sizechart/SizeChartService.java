package com.enunas.backend.sizechart;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.brandpartner.BrandPartnerRepository;
import com.enunas.backend.product.Gender;
import com.enunas.backend.product.Product;
import com.enunas.backend.sizechart.dto.SizeChartRequestDto;
import com.enunas.backend.sizechart.dto.SizeChartResponseDto;
import com.enunas.backend.sizechart.dto.SizeChartRowDto;
import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class SizeChartService {

    private final SizeChartRepository repository;
    private final BrandPartnerRepository brandPartnerRepository;

    @Transactional(readOnly = true)
    public List<SizeChartResponseDto> list(User user) {
        return repository.findByBrandIdOrderByNameAscIdAsc(brandOf(user).getId()).stream()
                .map(SizeChartResponseDto::from).toList();
    }

    @Transactional(readOnly = true)
    public SizeChartResponseDto get(User user, Long id) {
        return SizeChartResponseDto.from(own(user, id));
    }

    @Transactional
    public SizeChartResponseDto create(User user, SizeChartRequestDto dto) {
        SizeChart chart = new SizeChart();
        chart.setBrand(brandOf(user));
        apply(chart, dto);
        return SizeChartResponseDto.from(repository.save(chart));
    }

    @Transactional
    public SizeChartResponseDto update(User user, Long id, SizeChartRequestDto dto) {
        SizeChart chart = own(user, id);
        apply(chart, dto);
        return SizeChartResponseDto.from(chart);
    }

    @Transactional
    public void delete(User user, Long id) {
        SizeChart chart = own(user, id);
        long products = repository.countProductsUsing(id);
        if (products > 0) throw new SizeChartInUseException(products);
        repository.delete(chart);
    }

    @Transactional(readOnly = true)
    public Page<SizeChartResponseDto> adminList(Long brandId, Pageable pageable) {
        Page<SizeChart> page = brandId == null ? repository.findAll(pageable) : repository.findByBrandId(brandId, pageable);
        return page.map(SizeChartResponseDto::from);
    }

    /** For attaching to a product. A missing and a foreign chart answer alike, so ids cannot be probed. */
    public SizeChart requireOwned(Long chartId, Long brandId) {
        return repository.findByIdAndBrandId(chartId, brandId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown size chart for this brand: " + chartId));
    }

    /** Attached chart, else the brand default for gender and kind, else (unisex only) the men's default. */
    public Optional<SizeChart> resolveFor(Product product) {
        if (product.getSizeChart() != null) return Optional.of(product.getSizeChart());
        GarmentKind kind = product.getGarmentKind();
        if (kind == null || product.getBrand() == null) return Optional.empty();
        Long brandId = product.getBrand().getId();
        // Products can also be OTHER, which charts do not have: treated like UNISEX.
        SizeChartGender gender = product.getGender() == Gender.MEN ? SizeChartGender.MEN
                : product.getGender() == Gender.WOMEN ? SizeChartGender.WOMEN : SizeChartGender.UNISEX;
        Optional<SizeChart> match = defaultFor(brandId, gender, kind);
        return match.isPresent() || gender != SizeChartGender.UNISEX
                ? match : defaultFor(brandId, SizeChartGender.MEN, kind);
    }

    private Optional<SizeChart> defaultFor(Long brandId, SizeChartGender gender, GarmentKind kind) {
        return repository.findByBrandIdAndGenderAndKindAndDefaultChartTrue(brandId, gender, kind);
    }

    private void apply(SizeChart chart, SizeChartRequestDto dto) {
        List<String> reasons = SizeChartValidator.validate(dto.kind(), dto.rows());
        if (!reasons.isEmpty()) throw new IllegalArgumentException(String.join("; ", reasons));

        boolean makeDefault = Boolean.TRUE.equals(dto.isDefault());
        if (makeDefault) {
            defaultFor(chart.getBrand().getId(), dto.gender(), dto.kind())
                    .filter(previous -> !previous.getId().equals(chart.getId()))
                    .ifPresent(previous -> {
                        previous.setDefaultChart(false);
                        repository.flush(); // before the new default is written, or the unique index trips
                    });
        }
        chart.setName(dto.name().trim());
        chart.setGender(dto.gender());
        chart.setKind(dto.kind());
        chart.setMeasurementType(dto.measurementType() == null ? MeasurementType.BODY : dto.measurementType());
        chart.setDefaultChart(makeDefault);
        chart.setUpdatedAt(LocalDateTime.now());

        chart.getRows().clear();
        int position = 0;
        for (SizeChartRowDto r : dto.rows()) {
            SizeChartRow row = new SizeChartRow();
            row.setChart(chart);
            row.setSize(r.size().trim());
            row.setPosition(position++);
            row.setChestMin(r.chestMin());
            row.setChestMax(r.chestMax());
            row.setWaistMin(r.waistMin());
            row.setWaistMax(r.waistMax());
            row.setHipsMin(r.hipsMin());
            row.setHipsMax(r.hipsMax());
            row.setShoulders(r.shoulders());
            row.setSleeve(r.sleeve());
            row.setInseam(r.inseam());
            chart.getRows().add(row);
        }
    }

    private SizeChart own(User user, Long id) {
        return repository.findByIdAndBrandId(id, brandOf(user).getId())
                .orElseThrow(() -> new SizeChartNotFoundException(id));
    }

    private BrandPartner brandOf(User user) {
        return brandPartnerRepository.findByUser(user).orElseThrow(
                () -> new IllegalStateException("No BrandPartner profile found for user: " + user.getEmail()));
    }
}
