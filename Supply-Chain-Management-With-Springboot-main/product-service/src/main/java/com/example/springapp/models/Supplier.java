package com.example.springapp.models;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.DynamicUpdate;
import org.springframework.data.domain.Persistable;

/**
 * A supplier (table "suppliers"). Its id is a text we choose ourselves (for example SUP-1001), so Spring Data
 * would treat a new supplier as existing and could overwrite a row with the same id. Persistable lets save()
 * ask isNew() instead.
 */
@Entity
@Table(name = "suppliers")
@DynamicUpdate
@Getter
@Setter
@NoArgsConstructor
public class Supplier implements Persistable<String> {

    @Id
    @Column(length = 50)
    private String id;

    @Column(nullable = false)
    private String name;

    @Column(name = "contact_person")
    private String contactPerson;

    private String email;

    @Column(length = 50)
    private String phone;

    @Column(length = 500)
    private String address;

    private Double rating;

    /** Lost-update check, the same as the version of Product. */
    @Version
    @Column(nullable = false, columnDefinition = "bigint not null default 0")
    @Setter(AccessLevel.NONE)
    private long version;

    /** True from newSupplier(id) until the first save. Memory only: no column, no getter (so not in the JSON). */
    @Transient
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private boolean newEntity;

    /** A supplier that is not stored yet: save() will INSERT it. */
    public static Supplier newSupplier(String id) {
        Supplier supplier = new Supplier();
        supplier.id = id;
        supplier.newEntity = true;
        return supplier;
    }

    /** save() asks this: true = INSERT, false = UPDATE. JsonIgnore keeps it out of the JSON. */
    @Override
    @JsonIgnore
    public boolean isNew() {
        return newEntity;
    }

    /** JPA calls this after a load or an insert: from then on the supplier is not new. */
    @PostLoad
    @PostPersist
    void markStored() {
        newEntity = false;
    }
}
