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
 * A supplier (table "suppliers"). Its id is a text we choose ourselves, for example SUP-1001.
 *
 * <p>Because we set the id ourselves, Spring Data cannot tell a new supplier from an existing one and would
 * overwrite an existing row with the same id. {@link Persistable#isNew()} tells it: a supplier made with
 * {@link #newSupplier} is new and is always inserted.
 *
 * <p>{@code @Version} protects against lost updates, as in {@link Product}.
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

    /** Optimistic-lock version, managed by Hibernate; existing rows get 0 from the column default. */
    @Version
    @Column(nullable = false, columnDefinition = "bigint not null default 0")
    @Setter(AccessLevel.NONE)
    private long version;

    @Transient
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private boolean newEntity;

    /** A supplier that has not been stored yet; {@code save()} will persist (INSERT) it. */
    public static Supplier newSupplier(String id) {
        Supplier supplier = new Supplier();
        supplier.id = id;
        supplier.newEntity = true;
        return supplier;
    }

    @Override
    @JsonIgnore
    public boolean isNew() {
        return newEntity;
    }

    @PostLoad
    @PostPersist
    void markStored() {
        newEntity = false;
    }
}
