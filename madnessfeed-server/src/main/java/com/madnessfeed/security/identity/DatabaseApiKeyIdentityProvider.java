package com.madnessfeed.security.identity;

import com.madnessfeed.backend.dao.UnitOfWork;
import com.madnessfeed.backend.model.User;
import com.madnessfeed.backend.model.UserRole.Role;
import com.madnessfeed.backend.service.UserService;
import com.madnessfeed.security.SessionPrincipal;

import io.quarkus.security.AuthenticationFailedException;
import io.quarkus.security.identity.AuthenticationRequestContext;
import io.quarkus.security.identity.IdentityProvider;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.TokenAuthenticationRequest;
import io.quarkus.security.runtime.QuarkusPrincipal;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import io.smallrye.mutiny.Uni;

import jakarta.inject.Singleton;

import lombok.RequiredArgsConstructor;

import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@RequiredArgsConstructor
@Singleton
public class DatabaseApiKeyIdentityProvider
        implements IdentityProvider<TokenAuthenticationRequest> {

    private final UnitOfWork unitOfWork;
    private final UserService userService;

    @Override
    public Class<TokenAuthenticationRequest> getRequestType() {
        return TokenAuthenticationRequest.class;
    }

    @Override
    public Uni<SecurityIdentity> authenticate(
            TokenAuthenticationRequest request, AuthenticationRequestContext context) {
        return context.runBlocking(() -> {
            Optional<User> user =
                    unitOfWork.call(() -> userService.login(request.getToken().getToken()));
            if (user.isEmpty()) {
                throw new AuthenticationFailedException("could not find a user with this api key");
            }

            Set<Role> roles = unitOfWork.call(() -> userService.getRoles(user.get()));
            return QuarkusSecurityIdentity.builder()
                    .setPrincipal(new QuarkusPrincipal(SessionPrincipal.of(user.get())))
                    .addRoles(roles.stream().map(Enum::name).collect(Collectors.toSet()))
                    .build();
        });
    }
}
