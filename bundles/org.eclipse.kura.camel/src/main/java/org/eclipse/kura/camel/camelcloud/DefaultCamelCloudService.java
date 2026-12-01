/*******************************************************************************
 * Copyright (c) 2011, 2020 Red Hat Inc and others
 * 
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 * 
 * SPDX-License-Identifier: EPL-2.0
 * 
 * Contributors:
 *  Red Hat Inc
 *******************************************************************************/
package org.eclipse.kura.camel.camelcloud;

import static org.apache.camel.ServiceStatus.Started;
import static org.eclipse.kura.camel.camelcloud.KuraCloudClientConstants.CAMEL_KURA_CLOUD_CONTROL;
import static org.eclipse.kura.camel.camelcloud.KuraCloudClientConstants.CAMEL_KURA_CLOUD_DEVICEID;
import static org.eclipse.kura.camel.camelcloud.KuraCloudClientConstants.CAMEL_KURA_CLOUD_MESSAGEID;
import static org.eclipse.kura.camel.camelcloud.KuraCloudClientConstants.CAMEL_KURA_CLOUD_PRIORITY;
import static org.eclipse.kura.camel.camelcloud.KuraCloudClientConstants.CAMEL_KURA_CLOUD_QOS;
import static org.eclipse.kura.camel.camelcloud.KuraCloudClientConstants.CAMEL_KURA_CLOUD_RETAIN;
import static org.eclipse.kura.camel.camelcloud.KuraCloudClientConstants.PROP_APP_ID;
import static org.eclipse.kura.camel.camelcloud.KuraCloudClientConstants.PROP_APP_TOPIC;
import static org.eclipse.kura.camel.camelcloud.KuraCloudClientConstants.PROP_CONTROL;
import static org.eclipse.kura.camel.camelcloud.KuraCloudClientConstants.PROP_DEVICE_ID;
import static org.eclipse.kura.camel.camelcloud.KuraCloudClientConstants.PROP_PRIORITY;
import static org.eclipse.kura.camel.camelcloud.KuraCloudClientConstants.PROP_QOS;
import static org.eclipse.kura.camel.camelcloud.KuraCloudClientConstants.PROP_RETAIN;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.ProducerTemplate;
import org.eclipse.kura.KuraErrorCode;
import org.eclipse.kura.KuraException;
import org.eclipse.kura.camel.internal.camelcloud.CamelCloudClient;
import org.eclipse.kura.camel.internal.camelcloud.CamelSubscriptionRoutes;
import org.eclipse.kura.cloud.CloudClient;
import org.eclipse.kura.cloudconnection.CloudConnectionManager;
import org.eclipse.kura.cloudconnection.CloudEndpoint;
import org.eclipse.kura.cloudconnection.listener.CloudConnectionListener;
import org.eclipse.kura.cloudconnection.listener.CloudDeliveryListener;
import org.eclipse.kura.cloudconnection.message.KuraMessage;
import org.eclipse.kura.cloudconnection.subscriber.listener.CloudSubscriberListener;
import org.eclipse.kura.message.KuraPayload;

/** A local Camel-backed cloud service. Connection state follows the Camel context. */
public class DefaultCamelCloudService implements CamelCloudService, CloudEndpoint, CloudConnectionManager {

    private final CamelContext camelContext;
    private final CamelSubscriptionRoutes routes;
    private final ProducerTemplate producer;
    private final Set<CamelCloudClient> clients = ConcurrentHashMap.newKeySet();
    private final Map<String, String> baseEndpoints = new ConcurrentHashMap<>();
    private volatile boolean disposed;

    public DefaultCamelCloudService(final CamelContext camelContext) {
        this.camelContext = camelContext;
        this.routes = new CamelSubscriptionRoutes(camelContext);
        this.producer = camelContext.createProducerTemplate();
    }

    @Override
    public synchronized CloudClient newCloudClient(final String applicationId) throws KuraException {
        if (this.disposed) {
            throw new KuraException(KuraErrorCode.SERVICE_UNAVAILABLE);
        }
        final var client = new CamelCloudClient(this.camelContext, applicationId, baseEndpoint(applicationId),
                this.routes, this.clients::remove);
        this.clients.add(client);
        return client;
    }

    @Override
    public String[] getCloudApplicationIdentifiers() {
        return this.clients.stream().map(CloudClient::getApplicationId).distinct().toArray(String[]::new);
    }

    @Override
    public boolean isConnected() {
        return !this.disposed && this.camelContext.getStatus() == Started;
    }

    @Override
    public void connect() {
        // The configured Camel context owns startup and shutdown.
    }

    @Override
    public void disconnect() {
        // The configured Camel context owns startup and shutdown.
    }

    @Override
    public void registerCloudConnectionListener(final CloudConnectionListener listener) {
        // The factory publishes the service for the lifetime of the configured context.
    }

    @Override
    public void unregisterCloudConnectionListener(final CloudConnectionListener listener) {
        // No connection listeners are retained.
    }

    @Override
    public String publish(final KuraMessage message) throws KuraException {
        if (!isConnected()) {
            throw new KuraException(KuraErrorCode.SERVICE_UNAVAILABLE);
        }
        final Map<String, Object> properties = message.getProperties();
        final String applicationId = (String) properties.get(PROP_APP_ID);
        final String topic = (String) properties.get(PROP_APP_TOPIC);
        final String deviceId = (String) properties.get(PROP_DEVICE_ID);
        if (applicationId == null || topic == null) {
            throw new KuraException(KuraErrorCode.INVALID_PARAMETER, "Application ID and application topic are required");
        }

        final Map<String, Object> headers = new HashMap<>();
        headers.put(CAMEL_KURA_CLOUD_DEVICEID, deviceId);
        headers.put(CAMEL_KURA_CLOUD_MESSAGEID, ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE));
        headers.put(CAMEL_KURA_CLOUD_QOS, properties.getOrDefault(PROP_QOS, 0));
        headers.put(CAMEL_KURA_CLOUD_PRIORITY, properties.getOrDefault(PROP_PRIORITY, 5));
        headers.put(CAMEL_KURA_CLOUD_RETAIN, properties.getOrDefault(PROP_RETAIN, false));
        headers.put(CAMEL_KURA_CLOUD_CONTROL, properties.getOrDefault(PROP_CONTROL, false));
        try {
            this.producer.sendBodyAndHeaders(target(applicationId, deviceId, topic), message.getPayload(), headers);
        } catch (final RuntimeException e) {
            throw new KuraException(KuraErrorCode.INTERNAL_ERROR, e);
        }
        // Delivery to a Camel route has no cloud acknowledgement.
        return null;
    }

    @Override
    public void registerSubscriber(final Map<String, Object> properties, final CloudSubscriberListener listener) {
        final String applicationId = (String) properties.get(PROP_APP_ID);
        final String topic = (String) properties.get(PROP_APP_TOPIC);
        final String deviceId = (String) properties.get(PROP_DEVICE_ID);
        if (applicationId == null || topic == null) {
            throw new IllegalArgumentException("Application ID and application topic are required");
        }
        try {
            this.routes.subscribe(target(applicationId, deviceId, topic), listener,
                    exchange -> listener.onMessageArrived(toKuraMessage(applicationId, topic, exchange)));
        } catch (final KuraException e) {
            throw new IllegalStateException("Unable to subscribe to the Camel cloud endpoint", e);
        }
    }

    @Override
    public void unregisterSubscriber(final CloudSubscriberListener listener) {
        this.routes.unsubscribe(listener);
    }

    @Override
    public void registerCloudDeliveryListener(final CloudDeliveryListener listener) {
        // Delivery to a Camel route has no cloud acknowledgement.
    }

    @Override
    public void unregisterCloudDeliveryListener(final CloudDeliveryListener listener) {
        // No delivery listeners are retained.
    }

    @Override
    public void registerBaseEndpoint(final String applicationId, final String baseEndpoint) {
        this.baseEndpoints.put(applicationId, baseEndpoint);
    }

    @Override
    public void release(final String applicationId) {
        this.clients.stream().filter(client -> applicationId.equals(client.getApplicationId()))
                .forEach(CloudClient::release);
    }

    public void dispose() {
        final List<Runnable> cleanup = new ArrayList<>();
        synchronized (this) {
            if (this.disposed) {
                return;
            }
            this.disposed = true;
            this.clients.forEach(client -> cleanup.add(client::release));
        }
        cleanup.add(this.routes::close);
        if (this.producer != null) {
            cleanup.add(this.producer::stop);
        }
        RuntimeException first = null;
        for (final Runnable task : cleanup) {
            try {
                task.run();
            } catch (final RuntimeException e) {
                if (first == null) {
                    first = e;
                } else if (first != e) {
                    first.addSuppressed(e);
                }
            }
        }
        if (first != null) {
            throw new IllegalStateException("Unable to dispose the Camel cloud service", first);
        }
    }

    private String baseEndpoint(final String app) {
        return this.baseEndpoints.getOrDefault(app, "seda:%s");
    }

    private String target(final String app, final String device, final String topic) {
        final String queue = device == null ? app + ":" + topic : device + ":" + app + ":" + topic;
        final String base = baseEndpoint(app);
        return base.contains("%s") ? String.format(base, queue) : base + queue;
    }

    private static KuraMessage toKuraMessage(final String app, final String topic, final Exchange exchange) {
        final var message = exchange.getMessage();
        final KuraPayload payload;
        if (message.getBody() instanceof KuraPayload kuraPayload) {
            payload = kuraPayload;
        } else {
            payload = new KuraPayload();
            payload.setBody(message.getBody(byte[].class));
        }

        final Map<String, Object> properties = new HashMap<>();
        properties.put(PROP_APP_ID, app);
        properties.put(PROP_APP_TOPIC, topic);
        properties.put("appTopic", topic);
        properties.put(PROP_DEVICE_ID, message.getHeader(CAMEL_KURA_CLOUD_DEVICEID, String.class));
        properties.put(PROP_QOS, message.getHeader(CAMEL_KURA_CLOUD_QOS, 0, Integer.class));
        properties.put(PROP_RETAIN, message.getHeader(CAMEL_KURA_CLOUD_RETAIN, true, Boolean.class));
        properties.put(PROP_CONTROL, message.getHeader(CAMEL_KURA_CLOUD_CONTROL, false, Boolean.class));
        properties.put(PROP_PRIORITY, message.getHeader(CAMEL_KURA_CLOUD_PRIORITY, 5, Integer.class));
        return new KuraMessage(payload, properties);
    }
}
