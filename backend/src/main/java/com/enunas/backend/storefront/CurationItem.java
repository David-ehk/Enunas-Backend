package com.enunas.backend.storefront;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

import java.io.Serializable;

/** One product at one position of one curated list (trendy, drops, cartUpsell, recommendations:SEGMENT). */
@Entity
@Table(name = "storefront_curation_items")
@IdClass(CurationItem.Key.class)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CurationItem implements Persistable<CurationItem.Key> {

    public record Key(String section, int position) implements Serializable {}

    @Id
    private String section;

    @Id
    private int position;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    /** Rows have assigned ids; without this, save() SELECTs each one before inserting it. */
    @Transient
    @Getter(AccessLevel.NONE)
    private boolean isNew = true;

    @Override
    public Key getId() {
        return new Key(section, position);
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    @PostLoad
    @PostPersist
    void markStored() {
        isNew = false;
    }

    public CurationItem(String section, int position, Long productId) {
        this.section = section;
        this.position = position;
        this.productId = productId;
    }
}
