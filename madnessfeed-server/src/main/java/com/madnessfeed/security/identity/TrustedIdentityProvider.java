package com.madnessfeed.security.identity;

import com.madnessfeed.backend.dao.UnitOfWork;
import com.madnessfeed.backend.dao.UserDAO;
import com.madnessfeed.backend.model.User;
import com.madnessfeed.backend.model.UserRole.Role;
import com.madnessfeed.backend.service.UserService;
import com.madnessfeed.backend.service.internal.PostLoginActivities;
import com.madnessfeed.security.SessionPrincipal;

import io.quarkus.security.AuthenticationFailedException;
import io.quarkus.security.identity.AuthenticationRequestContext;
import io.quarkus.security.identity.IdentityProvider;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.TrustedAuthenticationRequest;
import io.quarkus.security.runtime.QuarkusPrincipal;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import io.smallrye.mutiny.Uni;

import jakarta.inject.Singleton;

import lombok.RequiredArgsConstructor;

import java.util.Set;
import java.util.stream.Collectors;

@RequiredArgsConstructor
@Singleton
public class TrustedIdentityProvider implements IdentityProvider<TrustedAuthenticationRequest> {

    private final UnitOfWork unitOfWork;
    private final UserService userService;
    private final UserDAO userDAO;
    private final PostLoginActivities postLoginActivities;

    @Override
    public Class<TrustedAuthenticationRequest> getRequestType() {
        return TrustedAuthenticationRequest.class;
    }

    @Override
    public Uni<SecurityIdentity> authenticate(
            TrustedAuthenticationRequest request, AuthenticationRequestContext context) {
        return context.runBlocking(() -> {
            Long userId = SessionPrincipal.userId(request.getPrincipal());
            if (userId == null) {
                throw new AuthenticationFailedException("invalid session");
            }
            User user = unitOfWork.call(() -> userDAO.findById(userId));
            if (user == null) {
                throw new AuthenticationFailedException("user not found");
            }
            if (user.isDisabled()) {
                throw new AuthenticationFailedException("user is disabled");
            }
            if (!SessionPrincipal.matches(request.getPrincipal(), user)) {
                // the password changed since this session was created (or the session was created
                // by a version that didn't bind sessions to the password)
                throw new AuthenticationFailedException("session expired, please log in again");
            }

            // execute post login activities manually because we didn't call login() since
            // we received
            // a trusted authentication request
            unitOfWork.run(() -> postLoginActivities.executeFor(user));

            Set<Role> roles = unitOfWork.call(() -> userService.getRoles(user));
            return QuarkusSecurityIdentity.builder()
                    .setPrincipal(new QuarkusPrincipal(SessionPrincipal.of(user)))
                    .addRoles(roles.stream().map(Enum::name).collect(Collectors.toSet()))
                    .build();
        });
    }
}
