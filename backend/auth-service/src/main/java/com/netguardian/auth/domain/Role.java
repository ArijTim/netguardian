package com.netguardian.auth.domain;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Reference data seeded by V1__init_auth.sql. */
@Entity
@Table(name = "roles")
public class Role {

    @Id
    private Short id;
    private String name;
    private String description;

    protected Role() {
    }

    public Short getId() { return id; }
    public String getName() { return name; }
    public String getDescription() { return description; }
}
