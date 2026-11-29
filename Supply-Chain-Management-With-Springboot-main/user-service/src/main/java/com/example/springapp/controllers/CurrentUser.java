package com.example.springapp.controllers;

import com.example.common.security.AuthUser;
import com.example.common.security.SecurityUtils;
import com.example.common.web.UnauthorizedException;

/** Gives the controllers the logged-in caller. */
final class CurrentUser {

    private CurrentUser() {
    }

    /** The caller of the current request; 401 when nobody is logged in. */
    static AuthUser require() {
        return SecurityUtils.currentUser()
                .orElseThrow(() -> new UnauthorizedException("Authentication required"));
    }
}
