package com.ffreader.api.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** The library's defaults for newly added stories; a single row. */
@Entity
@Table(name = "app_settings")
@Getter
@Setter
@NoArgsConstructor
public class AppSettings {

    public static final int ID = 1;

    @Id
    private Integer id = ID;

    /** Comma-separated language codes every new story is translated into; empty for none. */
    @Column(name = "translate_languages", nullable = false)
    private String translateLanguages = "";

    /** Narrate every new story and translation. */
    @Column(nullable = false)
    private boolean narrate;

    private Instant updatedAt;

    @PrePersist
    @PreUpdate
    public void onSave() {
        this.updatedAt = Instant.now();
    }
}
