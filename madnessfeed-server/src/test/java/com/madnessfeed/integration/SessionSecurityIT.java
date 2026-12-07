package com.madnessfeed.integration;

import com.madnessfeed.ExceptionMappers.MadnessFeedApplicationError;
import com.madnessfeed.TestConstants;
import com.madnessfeed.frontend.exception.MadnessFeedExceptionType;
import com.madnessfeed.frontend.model.request.AddCategoryRequest;
import com.madnessfeed.frontend.model.request.AdminSaveUserRequest;
import com.madnessfeed.frontend.model.request.ProfileModificationRequest;
import com.madnessfeed.frontend.model.request.SubscribeRequest;
import com.madnessfeed.security.LoginThrottle;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.http.Header;
import io.restassured.specification.RequestSpecification;

import jakarta.inject.Inject;
import jakarta.ws.rs.core.HttpHeaders;

import org.apache.hc.core5.http.HttpStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.HttpCookie;
import java.util.List;
import java.util.stream.Collectors;

@QuarkusTest
class SessionSecurityIT extends BaseIT {

    private static final String USER_NAME = "someone";
    private static final String USER_PASSWORD = "Test1234!";

    @Inject LoginThrottle loginThrottle;

    @BeforeEach
    void setup() {
        loginThrottle.clear();
        initialSetup(TestConstants.ADMIN_USERNAME, TestConstants.ADMIN_PASSWORD);
    }

    @AfterEach
    void cleanup() {
        loginThrottle.clear();
    }

    @Test
    void sessionEndsWhenThePasswordChanges() {
        String cookies = formLogin(TestConstants.ADMIN_USERNAME, TestConstants.ADMIN_PASSWORD);
        withCookies(cookies).get("rest/user/profile").then().statusCode(HttpStatus.SC_OK);
        // the session survives being used
        withCookies(cookies).get("rest/user/profile").then().statusCode(HttpStatus.SC_OK);

        ProfileModificationRequest request = new ProfileModificationRequest();
        request.setCurrentPassword(TestConstants.ADMIN_PASSWORD);
        request.setNewPassword("MyNewPassword123!");
        asAdmin()
                .body(request)
                .contentType(ContentType.JSON)
                .post("rest/user/profile")
                .then()
                .statusCode(HttpStatus.SC_OK);

        withCookies(cookies).get("rest/user/profile").then().statusCode(HttpStatus.SC_UNAUTHORIZED);

        // logging in with the new password works
        String newCookies = formLogin(TestConstants.ADMIN_USERNAME, "MyNewPassword123!");
        withCookies(newCookies).get("rest/user/profile").then().statusCode(HttpStatus.SC_OK);
    }

    @Test
    void sessionEndsWhenTheUserIsDisabled() {
        long userId = saveUser(null, true);
        String cookies = formLogin(USER_NAME, USER_PASSWORD);
        withCookies(cookies).get("rest/user/profile").then().statusCode(HttpStatus.SC_OK);

        saveUser(userId, false);

        withCookies(cookies).get("rest/user/profile").then().statusCode(HttpStatus.SC_UNAUTHORIZED);
    }

    @Test
    void tooManyFailedLoginsAreRefused() {
        for (int i = 0; i < LoginThrottle.MAX_FAILED_ATTEMPTS; i++) {
            Assertions.assertEquals(
                    MadnessFeedExceptionType.WRONG_USERNAME_OR_PASSWORD,
                    failedLogin("wrong-password").type());
        }

        // even the right password is refused now
        Assertions.assertEquals(
                MadnessFeedExceptionType.MFA_TOO_MANY_ATTEMPTS,
                failedLogin(TestConstants.ADMIN_PASSWORD).type());
        RestAssured.given()
                .auth()
                .preemptive()
                .basic(TestConstants.ADMIN_USERNAME, TestConstants.ADMIN_PASSWORD)
                .get("rest/user/profile")
                .then()
                .statusCode(HttpStatus.SC_UNAUTHORIZED);

        loginThrottle.clear();
        formLogin(TestConstants.ADMIN_USERNAME, TestConstants.ADMIN_PASSWORD);
    }

    @Test
    void cannotSubscribeInTheCategoryOfAnotherUser() {
        AddCategoryRequest category = new AddCategoryRequest();
        category.setName("private");
        String adminCategoryId =
                asAdmin()
                        .body(category)
                        .contentType(ContentType.JSON)
                        .post("rest/category/add")
                        .then()
                        .statusCode(HttpStatus.SC_OK)
                        .extract()
                        .as(String.class);
        saveUser(null, true);

        SubscribeRequest request = new SubscribeRequest();
        request.setUrl(getFeedUrl());
        request.setTitle("title");
        request.setCategoryId(adminCategoryId);
        RestAssured.given()
                .auth()
                .preemptive()
                .basic(USER_NAME, USER_PASSWORD)
                .body(request)
                .contentType(ContentType.JSON)
                .post("rest/feed/subscribe")
                .then()
                .statusCode(HttpStatus.SC_NOT_FOUND);
    }

    @Test
    void securityHeaders() {
        RestAssured.given()
                .get("rest/server/get")
                .then()
                .statusCode(HttpStatus.SC_OK)
                .header("X-Content-Type-Options", "nosniff")
                .header("Referrer-Policy", "no-referrer")
                .header("Content-Security-Policy", "object-src 'none'; base-uri 'self'");
    }

    private long saveUser(Long id, boolean enabled) {
        AdminSaveUserRequest user = new AdminSaveUserRequest();
        user.setId(id);
        user.setName(USER_NAME);
        user.setPassword(id == null ? USER_PASSWORD : null);
        user.setEnabled(enabled);
        return Long.parseLong(
                asAdmin()
                        .body(user)
                        .contentType(ContentType.JSON)
                        .post("rest/admin/user/save")
                        .then()
                        .statusCode(HttpStatus.SC_OK)
                        .extract()
                        .asString());
    }

    private static RequestSpecification asAdmin() {
        return RestAssured.given()
                .auth()
                .preemptive()
                .basic(TestConstants.ADMIN_USERNAME, TestConstants.ADMIN_PASSWORD);
    }

    private static RequestSpecification withCookies(String cookies) {
        return RestAssured.given().auth().none().header(HttpHeaders.COOKIE, cookies);
    }

    private static MadnessFeedApplicationError failedLogin(String password) {
        return RestAssured.given()
                .auth()
                .none()
                .formParams("j_username", TestConstants.ADMIN_USERNAME, "j_password", password)
                .post("j_security_check")
                .then()
                .statusCode(HttpStatus.SC_UNAUTHORIZED)
                .extract()
                .as(MadnessFeedApplicationError.class);
    }

    private static String formLogin(String name, String password) {
        List<Header> setCookieHeaders =
                RestAssured.given()
                        .auth()
                        .none()
                        .formParams("j_username", name, "j_password", password)
                        .post("j_security_check")
                        .then()
                        .statusCode(HttpStatus.SC_OK)
                        .extract()
                        .headers()
                        .getList(HttpHeaders.SET_COOKIE);
        return setCookieHeaders.stream()
                .flatMap(h -> HttpCookie.parse(h.getValue()).stream())
                .map(HttpCookie::toString)
                .collect(Collectors.joining(";"));
    }
}
