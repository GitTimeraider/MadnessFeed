package com.madnessfeed.integration;

import com.madnessfeed.TestConstants;
import com.madnessfeed.frontend.model.ServerInfo;
import com.madnessfeed.frontend.model.request.MfaLoginRequest;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;

import org.apache.hc.core5.http.HttpStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

@QuarkusTest
@TestProfile(NetworkAccessIT.AllowedNetworksProfile.class)
class NetworkAccessIT extends BaseIT {

    private static final String ALLOWED_IP = "192.168.1.20";
    private static final String EXTERNAL_IP = "203.0.113.5";

    @BeforeEach
    void setup() {
        initialSetup(TestConstants.ADMIN_USERNAME, TestConstants.ADMIN_PASSWORD);
    }

    @AfterEach
    void cleanup() {
        RestAssured.reset();
    }

    @Test
    void externalClientsCanOnlyOpenPublicPages() {
        // the single page application is served, it renders the public pages
        from(EXTERNAL_IP).get("/").then().statusCode(HttpStatus.SC_OK);

        ServerInfo infos =
                from(EXTERNAL_IP)
                        .get("rest/server/get")
                        .then()
                        .statusCode(HttpStatus.SC_OK)
                        .extract()
                        .as(ServerInfo.class);
        Assertions.assertTrue(infos.isAccessRestricted());
        Assertions.assertNull(infos.getVersion());

        // public page api is reachable (404: unknown token)
        from(EXTERNAL_IP)
                .get("rest/public/unknown/tree")
                .then()
                .statusCode(HttpStatus.SC_NOT_FOUND);

        // robots.txt and security.txt are reachable (404: security.txt is not configured)
        from(EXTERNAL_IP).get("robots.txt").then().statusCode(HttpStatus.SC_OK);
        from(EXTERNAL_IP)
                .get(".well-known/security.txt")
                .then()
                .statusCode(HttpStatus.SC_NOT_FOUND);

        // everything else is refused
        from(EXTERNAL_IP)
                .formParams(
                        "j_username",
                        TestConstants.ADMIN_USERNAME,
                        "j_password",
                        TestConstants.ADMIN_PASSWORD)
                .post("j_security_check")
                .then()
                .statusCode(HttpStatus.SC_FORBIDDEN);
        from(EXTERNAL_IP)
                .auth()
                .preemptive()
                .basic(TestConstants.ADMIN_USERNAME, TestConstants.ADMIN_PASSWORD)
                .get("rest/user/profile")
                .then()
                .statusCode(HttpStatus.SC_FORBIDDEN);
        MfaLoginRequest login = new MfaLoginRequest();
        login.setName(TestConstants.ADMIN_USERNAME);
        login.setPassword(TestConstants.ADMIN_PASSWORD);
        from(EXTERNAL_IP)
                .body(login)
                .contentType(ContentType.JSON)
                .post("rest/mfa/login/options")
                .then()
                .statusCode(HttpStatus.SC_FORBIDDEN);
        from(EXTERNAL_IP).get("rest/fever/user/1").then().statusCode(HttpStatus.SC_FORBIDDEN);
        from(EXTERNAL_IP)
                .get("rest/googlereader/reader/api/0/user-info")
                .then()
                .statusCode(HttpStatus.SC_FORBIDDEN);
        from(EXTERNAL_IP).get("ws").then().statusCode(HttpStatus.SC_FORBIDDEN);
        from(EXTERNAL_IP).get("openapi").then().statusCode(HttpStatus.SC_FORBIDDEN);
        from(EXTERNAL_IP).get("custom_css.css").then().statusCode(HttpStatus.SC_FORBIDDEN);
        from("2001:db8::1").get("rest/user/profile").then().statusCode(HttpStatus.SC_FORBIDDEN);
    }

    @Test
    void forgedForwardedAddressIsRefused() {
        // reverse proxies append the address of the client to the X-Forwarded-For header sent by
        // the client: an external client pretending to be on an allowed network is still refused
        from(ALLOWED_IP + ", " + EXTERNAL_IP)
                .get("rest/user/profile")
                .then()
                .statusCode(HttpStatus.SC_FORBIDDEN);
        from(EXTERNAL_IP + ", " + ALLOWED_IP)
                .get("rest/user/profile")
                .then()
                .statusCode(HttpStatus.SC_FORBIDDEN);
        from(ALLOWED_IP + ", not-an-address")
                .get("rest/user/profile")
                .then()
                .statusCode(HttpStatus.SC_FORBIDDEN);
        RestAssured.given()
                .header("X-Forwarded-For", ALLOWED_IP)
                .header("X-Forwarded-For", EXTERNAL_IP)
                .get("rest/user/profile")
                .then()
                .statusCode(HttpStatus.SC_FORBIDDEN);
        ServerInfo infos =
                from(ALLOWED_IP + ", " + EXTERNAL_IP)
                        .get("rest/server/get")
                        .then()
                        .statusCode(HttpStatus.SC_OK)
                        .extract()
                        .as(ServerInfo.class);
        Assertions.assertTrue(infos.isAccessRestricted());

        // a chain of allowed addresses (e.g. two reverse proxies on the local network) is accepted
        from(ALLOWED_IP + ", 192.168.1.20:4321")
                .auth()
                .preemptive()
                .basic(TestConstants.ADMIN_USERNAME, TestConstants.ADMIN_PASSWORD)
                .get("rest/user/profile")
                .then()
                .statusCode(HttpStatus.SC_OK);
    }

    @Test
    void allowedClients() {
        ServerInfo infos =
                from(ALLOWED_IP)
                        .get("rest/server/get")
                        .then()
                        .statusCode(HttpStatus.SC_OK)
                        .extract()
                        .as(ServerInfo.class);
        Assertions.assertFalse(infos.isAccessRestricted());
        Assertions.assertNotNull(infos.getVersion());

        from(ALLOWED_IP)
                .formParams(
                        "j_username",
                        TestConstants.ADMIN_USERNAME,
                        "j_password",
                        TestConstants.ADMIN_PASSWORD)
                .post("j_security_check")
                .then()
                .statusCode(HttpStatus.SC_OK);
        from("fd12::5")
                .auth()
                .preemptive()
                .basic(TestConstants.ADMIN_USERNAME, TestConstants.ADMIN_PASSWORD)
                .get("rest/user/profile")
                .then()
                .statusCode(HttpStatus.SC_OK);

        // localhost (no forwarded address) is always allowed
        RestAssured.given()
                .auth()
                .preemptive()
                .basic(TestConstants.ADMIN_USERNAME, TestConstants.ADMIN_PASSWORD)
                .get("rest/user/profile")
                .then()
                .statusCode(HttpStatus.SC_OK);
    }

    private static RequestSpecification from(String clientAddress) {
        return RestAssured.given().header("X-Forwarded-For", clientAddress);
    }

    public static class AllowedNetworksProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            // simulates a reverse proxy running on localhost and forwarding the client address
            return Map.of(
                    "madnessfeed.allowed-networks", "192.168.1.0/24, fd00::/8",
                    "quarkus.http.proxy.proxy-address-forwarding", "true",
                    "quarkus.http.proxy.allow-x-forwarded", "true",
                    "quarkus.http.proxy.trusted-proxies", "127.0.0.1,0:0:0:0:0:0:0:1");
        }
    }
}
