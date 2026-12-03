/*
 * Copyright 2026 Danish Maritime Authority.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.niord.core.promulgation;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.junit.jupiter.api.Test;
import org.niord.core.NiordApp;
import org.niord.core.message.Message;
import org.niord.core.message.MessageQueryService;
import org.niord.model.message.Status;
import org.springframework.test.util.ReflectionTestUtils;
import twitter4j.StatusUpdate;
import twitter4j.Twitter;
import twitter4j.TwitterFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the message link in a tweet composed by {@code TwitterPromulgationService.computeTweet}.
 *
 * <p>The default format links to the message through {@code ${admin-app-url}}. A format stored in
 * {@link TwitterSettings} may instead build the hash-routed link {@code ${base-uri}/#/message/${uid}};
 * the composed tweet carries the same link form either way. {@code ${base-uri}} itself keeps expanding
 * to the base URI, since a stored format may use it for other links.
 *
 * <p>No container: the service is built with a mocked {@link NiordApp}, and the tweet is composed from a
 * plain {@link Message}. Sending it is covered by {@code TwitterPromulgationHttpITTest}.
 *
 * <p>A non-production deployment ({@link NiordApp#isNonProduction()}) holds a copy of production's messages and posts
 * none of them: the promulgation returns before the Twitter client is made, and before the settings are read. The
 * production case beside it shows that the same message, settings and client do post.
 */
public class TwitterPromulgationServiceTest {

    private static final String BASE_URI = "http://localhost:8888";
    private static final String ADMIN_APP = "https://admin.example.org";

    private static TwitterPromulgationService service(String messageLinkBaseUri) {
        NiordApp app = mock(NiordApp.class);
        when(app.getLanguages()).thenReturn(new String[]{"en"});
        when(app.getDefaultLanguage()).thenReturn("en");
        when(app.getBaseUri()).thenReturn(BASE_URI);
        when(app.getMessageLinkBaseUri()).thenReturn(messageLinkBaseUri);
        return new TwitterPromulgationService(null, null, app);
    }

    private static Message message() {
        Message message = new Message();
        message.setUid("5a8c2f9e-1d2b");
        message.setShortId("NW-015-17");
        return message;
    }

    @Test
    public void theDefaultFormatLinksToTheMessageInTheAdminApp() {
        assertEquals("NW-015-17 Buoy missing https://admin.example.org/messages?messageId=5a8c2f9e-1d2b",
                service(ADMIN_APP).computeTweet(message(), null, "Buoy missing"));
    }

    @Test
    public void theDefaultFormatLinksToTheBaseUriWhenNoAdminAppIsConfigured() {
        assertEquals("NW-015-17 Buoy missing http://localhost:8888/messages?messageId=5a8c2f9e-1d2b",
                service(BASE_URI).computeTweet(message(), "", "Buoy missing"));
    }

    @Test
    public void aStoredFormatWithAHashRoutedLinkGetsTheAdminAppLink() {
        assertEquals("NW-015-17 Buoy missing https://admin.example.org/messages?messageId=5a8c2f9e-1d2b",
                service(ADMIN_APP).computeTweet(message(), "${short-id} ${tweet} ${base-uri}/#/message/${uid}",
                        "Buoy missing"));
    }

    @Test
    public void baseUriStillExpandsToTheBaseUri() {
        assertEquals("Buoy missing http://localhost:8888/rest/message-map-image/5a8c2f9e-1d2b.png",
                service(ADMIN_APP).computeTweet(message(), "${tweet} ${base-uri}/rest/message-map-image/${uid}.png",
                        "Buoy missing"));
    }

    // ------------------------------------------------------------------------------------------- //
    // A non-production deployment posts nothing
    // ------------------------------------------------------------------------------------------- //

    /** The parts a published message with an active Twitter promulgation and valid settings is posted through */
    private static final class Posting {
        final NiordApp app = mock(NiordApp.class);
        final MessageQueryService messages = mock(MessageQueryService.class);
        final EntityManager em = mock(EntityManager.class);
        final TwitterFactory factory = mock(TwitterFactory.class);
        final Twitter twitter = mock(Twitter.class);
        final TwitterPromulgationService service;

        @SuppressWarnings("unchecked")
        Posting(boolean nonProduction) {
            when(app.isNonProduction()).thenReturn(nonProduction);
            when(app.getLanguages()).thenReturn(new String[]{"en"});
            when(app.getDefaultLanguage()).thenReturn("en");
            when(app.getBaseUri()).thenReturn(BASE_URI);
            when(app.getMessageLinkBaseUri()).thenReturn(ADMIN_APP);

            PromulgationType type = new PromulgationType();
            type.setTypeId("twitter");
            type.setActive(true);
            TwitterMessagePromulgation promulgation = mock(TwitterMessagePromulgation.class);
            when(promulgation.isPromulgate()).thenReturn(true);
            when(promulgation.promulgationDataDefined()).thenReturn(true);
            when(promulgation.getType()).thenReturn(type);
            when(promulgation.getTweet()).thenReturn("Buoy missing");
            Message message = message();
            message.setStatus(Status.PUBLISHED);
            message.getPromulgations().add(promulgation);
            when(messages.findByUid(message.getUid())).thenReturn(message);

            TwitterSettings settings = new TwitterSettings();
            settings.setPromulgationType(type);
            settings.setApiKey("key");
            settings.setApiSecret("secret");
            settings.setAccessToken("token");
            settings.setAccessTokenSecret("token-secret");
            settings.setFormat("${tweet}");
            TypedQuery<TwitterSettings> query = mock(TypedQuery.class);
            when(query.setParameter(anyString(), any())).thenReturn(query);
            when(query.getSingleResult()).thenReturn(settings);
            when(em.createNamedQuery("TwitterSettings.findByType", TwitterSettings.class)).thenReturn(query);
            when(factory.getInstance()).thenReturn(twitter);

            service = new TwitterPromulgationService(null, messages, app);
            service.twitterFactory = factory;
            ReflectionTestUtils.setField(service, "em", em);
        }
    }

    @Test
    public void productionPostsThePublishedMessage() throws Exception {
        Posting posting = new Posting(false);

        posting.service.checkPromulgateMessage(message().getUid());

        verify(posting.twitter).updateStatus(any(StatusUpdate.class));
    }

    @Test
    public void aNonProductionDeploymentNeverReachesTheTwitterClient() {
        Posting posting = new Posting(true);

        posting.service.checkPromulgateMessage(message().getUid());

        verifyNoInteractions(posting.factory, posting.twitter, posting.em);
    }
}
