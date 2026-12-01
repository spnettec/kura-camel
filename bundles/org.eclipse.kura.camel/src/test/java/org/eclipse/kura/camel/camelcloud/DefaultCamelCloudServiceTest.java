/*******************************************************************************
 * Copyright (c) 2017, 2022 Eurotech and/or its affiliates and others
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Eurotech
 ******************************************************************************/
package org.eclipse.kura.camel.camelcloud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.impl.DefaultCamelContext;
import org.eclipse.kura.KuraException;
import org.eclipse.kura.camel.internal.camelcloud.CamelCloudClient;
import org.eclipse.kura.cloud.CloudClient;
import org.eclipse.kura.cloud.CloudClientListener;
import org.eclipse.kura.cloudconnection.message.KuraMessage;
import org.eclipse.kura.cloudconnection.subscriber.listener.CloudSubscriberListener;
import org.eclipse.kura.message.KuraPayload;
import org.eclipse.kura.core.testutil.TestUtil;
import org.junit.jupiter.api.Test;

public class DefaultCamelCloudServiceTest {

    @Test
    public void testNewClientDefaultEndpointRelease() throws KuraException, NoSuchFieldException {
        CamelContext camelContextMock = mock(CamelContext.class);
        ProducerTemplate nativeProducer = mock(ProducerTemplate.class);
        ProducerTemplate legacyProducer = mock(ProducerTemplate.class);
        when(camelContextMock.createProducerTemplate()).thenReturn(nativeProducer, legacyProducer);

        DefaultCamelCloudService dccs = new DefaultCamelCloudService(camelContextMock);

        String applicationId = "app";
        CloudClient cloudClient = dccs.newCloudClient(applicationId);

        assertNotNull(cloudClient);
        assertTrue(cloudClient instanceof CamelCloudClient);
        assertEquals(cloudClient.getApplicationId(), applicationId);

        String endp = (String) TestUtil.getFieldValue(cloudClient, "baseEndpoint");
        assertEquals("seda:%s", endp);

        // check registered clients
        String[] identifiers = dccs.getCloudApplicationIdentifiers();
        assertEquals(1, identifiers.length);
        assertEquals(identifiers[0], applicationId);

        // release
        dccs.release(applicationId);

        // check registered clients
        identifiers = dccs.getCloudApplicationIdentifiers();
        assertEquals(0, identifiers.length);

        verify(legacyProducer, times(1)).stop();
    }

    @Test
    public void testNewClientCustomEndpointDispose() throws KuraException, NoSuchFieldException {
        CamelContext camelContextMock = mock(CamelContext.class);
        ProducerTemplate nativeProducer = mock(ProducerTemplate.class);
        ProducerTemplate legacyProducer = mock(ProducerTemplate.class);
        when(camelContextMock.createProducerTemplate()).thenReturn(nativeProducer, legacyProducer);

        DefaultCamelCloudService dccs = new DefaultCamelCloudService(camelContextMock);

        String applicationId = "app";

        String endpoint = "endpoint";
        dccs.registerBaseEndpoint(applicationId, endpoint);

        CloudClient cloudClient = dccs.newCloudClient(applicationId);

        assertNotNull(cloudClient);
        assertTrue(cloudClient instanceof CamelCloudClient);
        assertEquals(cloudClient.getApplicationId(), applicationId);

        String endp = (String) TestUtil.getFieldValue(cloudClient, "baseEndpoint");
        assertEquals(endpoint, endp);

        // check registered clients
        String[] identifiers = dccs.getCloudApplicationIdentifiers();
        assertEquals(1, identifiers.length);
        assertEquals(identifiers[0], applicationId);

        // release all clients
        dccs.dispose();

        // check registered clients
        identifiers = dccs.getCloudApplicationIdentifiers();
        assertEquals(0, identifiers.length);

        verify(legacyProducer, times(1)).stop();
        verify(nativeProducer, times(1)).stop();
    }

    @Test
    public void testNewClientDisposeError() throws KuraException, NoSuchFieldException {
        CamelContext camelContextMock = mock(CamelContext.class);
        ProducerTemplate nativeProducer = mock(ProducerTemplate.class);
        ProducerTemplate legacyProducer = mock(ProducerTemplate.class);
        when(camelContextMock.createProducerTemplate()).thenReturn(nativeProducer, legacyProducer);
        doThrow(new RuntimeException("test")).when(legacyProducer).stop();

        DefaultCamelCloudService dccs = new DefaultCamelCloudService(camelContextMock);

        String applicationId = "app";

        CloudClient cloudClient = dccs.newCloudClient(applicationId);

        assertNotNull(cloudClient);
        assertTrue(cloudClient instanceof CamelCloudClient);
        assertEquals(cloudClient.getApplicationId(), applicationId);

        // check registered clients
        String[] identifiers = dccs.getCloudApplicationIdentifiers();
        assertEquals(1, identifiers.length);
        assertEquals(identifiers[0], applicationId);

        // release all clients with exception
        try {
            dccs.dispose();
            fail("Exception was expected.");
        } catch (RuntimeException e) {
            assertNotNull(e.getCause());
            assertEquals("test", e.getCause().getMessage());
        }

        // check registered clients
        identifiers = dccs.getCloudApplicationIdentifiers();
        assertEquals(0, identifiers.length);

        verify(legacyProducer, times(1)).stop();
        verify(nativeProducer, times(1)).stop();
    }
    @Test
    void nativeAndLegacyListenersShareOneRealRouteAndReleaseIndependently() throws Exception {
        try (var context = new DefaultCamelContext()) {
            context.start();
            final var service = new DefaultCamelCloudService(context);
            service.registerBaseEndpoint("app", "direct:%s");
            final CloudClient legacy = service.newCloudClient("app");
            final CloudClientListener legacyListener = mock(CloudClientListener.class);
            legacy.addCloudClientListener(legacyListener);
            final var received = new AtomicReference<KuraMessage>();
            final CloudSubscriberListener nativeListener = received::set;
            final var selection = Map.<String, Object>of("APP_ID", "app", "APP_TOPIC", "example");
            try {
                legacy.subscribe("example", 1);
                service.registerSubscriber(selection, nativeListener);
                await(() -> context.getRoutes().size() == 1
                        && context.getRouteController().getRouteStatus(context.getRoutes().getFirst().getId()).isStarted());
                final var payload = new KuraPayload();
                payload.addMetric("example", 7);
                assertEquals(null, service.publish(new KuraMessage(payload, selection)));
                assertEquals(payload, received.get().getPayload());
                assertEquals("example", received.get().getProperties().get("APP_TOPIC"));
                verify(legacyListener).onMessageArrived(null, "camel", payload, 0, true);
                assertEquals(1, context.getRoutes().size());

                legacy.release();
                received.set(null);
                service.publish(new KuraMessage(payload, selection));
                assertEquals(payload, received.get().getPayload());
                verify(legacyListener, times(1)).onMessageArrived(null, "camel", payload, 0, true);

                service.unregisterSubscriber(nativeListener);
                await(() -> context.getRoutes().isEmpty());
            } finally {
                service.dispose();
            }
        }
    }

    private static void await(final BooleanSupplier ready) throws InterruptedException {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!ready.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "Camel route did not reach the required state");
            Thread.sleep(20);
        }
    }
}
