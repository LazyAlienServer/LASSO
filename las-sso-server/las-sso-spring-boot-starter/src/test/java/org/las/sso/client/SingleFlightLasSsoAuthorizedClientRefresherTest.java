package org.las.sso.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;

class SingleFlightLasSsoAuthorizedClientRefresherTest {

    @Test
    void passesTheCurrentServletRequestAndResponseToTheAuthorizedClientManager() {
        var manager = mock(OAuth2AuthorizedClientManager.class);
        var captured = new AtomicReference<OAuth2AuthorizeRequest>();
        when(manager.authorize(any()))
                .thenAnswer(
                        invocation -> {
                            captured.set(invocation.getArgument(0));
                            return mock(OAuth2AuthorizedClient.class);
                        });
        var refresher =
                new SingleFlightLasSsoAuthorizedClientRefresher(
                        manager, new LasSsoClientProperties("las-sso", null));
        var authentication =
                UsernamePasswordAuthenticationToken.authenticated(
                        "user-id", null, java.util.List.of());
        var request = new MockHttpServletRequest();
        var response = new MockHttpServletResponse();

        refresher.refresh(authentication, request, response);

        assertThat(captured.get().getClientRegistrationId()).isEqualTo("las-sso");
        assertThat(captured.get().getPrincipal()).isSameAs(authentication);
        HttpServletRequest capturedRequest =
                captured.get().getAttribute(HttpServletRequest.class.getName());
        HttpServletResponse capturedResponse =
                captured.get().getAttribute(HttpServletResponse.class.getName());
        assertThat(capturedRequest).isSameAs(request);
        assertThat(capturedResponse).isSameAs(response);
    }

    @Test
    void concurrentRequestsForTheSameSessionShareOneRefreshAttempt() throws Exception {
        var manager = mock(OAuth2AuthorizedClientManager.class);
        var client = mock(OAuth2AuthorizedClient.class);
        var refresher =
                new SingleFlightLasSsoAuthorizedClientRefresher(
                        manager, new LasSsoClientProperties("las-sso", null));
        var authentication =
                UsernamePasswordAuthenticationToken.authenticated(
                        "user-id", null, java.util.List.of());
        var session = new MockHttpSession();
        var firstRequest = new MockHttpServletRequest();
        firstRequest.setSession(session);
        var secondRequest = new MockHttpServletRequest();
        secondRequest.setSession(session);
        var secondResponse = new MockHttpServletResponse();
        var second =
                new FutureTask<Void>(
                        () -> refresher.refresh(authentication, secondRequest, secondResponse),
                        null);

        // Reading the session ID precedes joining the refresh. Keep the owner in authorize
        // until the dedicated follower thread is waiting, not merely holding the same key.
        when(manager.authorize(any()))
                .thenAnswer(
                        invocation -> {
                            var follower = Thread.ofPlatform().daemon().start(second);
                            await().atMost(5, TimeUnit.SECONDS)
                                    .until(
                                            () ->
                                                    follower.getState() == Thread.State.WAITING
                                                            || second.isDone());
                            assertThat(second).isNotDone();
                            return client;
                        })
                .thenReturn(client);

        refresher.refresh(authentication, firstRequest, new MockHttpServletResponse());
        second.get(10, TimeUnit.SECONDS);

        verify(manager, times(1)).authorize(any());
    }

    @Test
    void concurrentRequestsForDifferentSessionsDoNotShareARefreshAttempt() throws Exception {
        var manager = mock(OAuth2AuthorizedClientManager.class);
        var bothRefreshesEntered = new CountDownLatch(2);
        var calls = new AtomicInteger();
        when(manager.authorize(any()))
                .thenAnswer(
                        invocation -> {
                            calls.incrementAndGet();
                            bothRefreshesEntered.countDown();
                            assertThat(bothRefreshesEntered.await(5, TimeUnit.SECONDS)).isTrue();
                            return mock(OAuth2AuthorizedClient.class);
                        });
        var refresher =
                new SingleFlightLasSsoAuthorizedClientRefresher(
                        manager, new LasSsoClientProperties("las-sso", null));
        var authentication =
                UsernamePasswordAuthenticationToken.authenticated(
                        "same-subject", null, java.util.List.of());
        var firstRequest = new MockHttpServletRequest();
        firstRequest.setSession(new NamedSession("session-a"));
        var secondRequest = new MockHttpServletRequest();
        secondRequest.setSession(new NamedSession("session-b"));

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first =
                    executor.submit(
                            () ->
                                    refresher.refresh(
                                            authentication,
                                            firstRequest,
                                            new MockHttpServletResponse()));
            var second =
                    executor.submit(
                            () ->
                                    refresher.refresh(
                                            authentication,
                                            secondRequest,
                                            new MockHttpServletResponse()));
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        }

        assertThat(calls).hasValue(2);
    }

    private static final class NamedSession extends MockHttpSession {

        private final String id;

        private NamedSession(String id) {
            this.id = id;
        }

        @Override
        public String getId() {
            return id;
        }
    }
}
