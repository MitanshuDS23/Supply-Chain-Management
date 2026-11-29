package com.example.common.web;

import com.example.common.validation.ValidDate;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PagingAndValidDateTest {

    record Req(@ValidDate LocalDate due) {
    }

    @Test
    void pagingRejectsBadValues() {
        assertThat(Paging.of(0, 20).getPageSize()).isEqualTo(20);
        assertThatThrownBy(() -> Paging.of(-1, 20)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> Paging.of(0, 0)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> Paging.of(0, 501)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> Paging.of(Integer.MAX_VALUE, 500)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void validDateBounds() {
        Validator v = Validation.buildDefaultValidatorFactory().getValidator();
        assertThat(v.validate(new Req(LocalDate.of(2030, 1, 1)))).isEmpty();
        assertThat(v.validate(new Req(null))).isEmpty();
        assertThat(v.validate(new Req(LocalDate.of(10000, 1, 1)))).hasSize(1);
        assertThat(v.validate(new Req(LocalDate.of(1, 1, 1)))).hasSize(1);
    }
}
