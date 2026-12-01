package com.codeja.master_acdc.identity.infrastructure.adapters.in.web;

import io.swagger.v3.oas.annotations.media.Schema;

record TokenResponseSchema(
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String accessToken,
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long expiresIn) {}
