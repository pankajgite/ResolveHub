package com.resolvehub.identity.dto.response;

import java.util.*;

public record StaffContext(UUID staffId, String displayName, String email, UUID organizationId,
                           String organizationName, String organizationSlug, UUID membershipId,
                           Set<String> roles, Set<String> permissions) {}
