/*******************************************************************************
 * Copyright (c) 2026 Eurotech and/or its affiliates and others
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.kura.camel.internal.camelcloud;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

import org.apache.camel.CamelContext;
import org.apache.camel.Processor;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.impl.engine.DefaultShutdownStrategy;
import org.eclipse.kura.KuraErrorCode;
import org.eclipse.kura.KuraException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** One consuming Camel route per target, shared by the legacy and native listeners. */
public final class CamelSubscriptionRoutes {

    private static final Logger logger = LoggerFactory.getLogger(CamelSubscriptionRoutes.class);
    private final CamelContext context;
    private final Map<String, Subscription> routes = new ConcurrentHashMap<>();
    private ExecutorService executor;
    private volatile boolean closed;

    public CamelSubscriptionRoutes(final CamelContext context) {
        this.context = context;
    }

    public synchronized void subscribe(final String target, final Object owner, final Processor processor)
            throws KuraException {
        if (this.closed) {
            throw new KuraException(KuraErrorCode.SERVICE_UNAVAILABLE);
        }
        final Subscription subscription = this.routes.computeIfAbsent(target, ignored -> new Subscription());
        final Processor previous = subscription.listeners.put(owner, processor);
        try {
            schedule(target);
        } catch (final KuraException e) {
            if (previous == null) {
                subscription.listeners.remove(owner);
            } else {
                subscription.listeners.put(owner, previous);
            }
            throw e;
        }
    }

    public synchronized void unsubscribe(final String target, final Object owner) throws KuraException {
        final Subscription subscription = this.routes.get(target);
        if (subscription != null && subscription.listeners.remove(owner) != null && !this.closed) {
            schedule(target);
        }
    }

    public synchronized void unsubscribe(final Object owner) {
        for (final String target : this.routes.keySet()) {
            try {
                unsubscribe(target, owner);
            } catch (final KuraException e) {
                logger.warn("Failed to schedule removal of a Camel cloud subscription", e);
            }
        }
    }

    public void close() {
        final ExecutorService existing;
        synchronized (this) {
            this.closed = true;
            this.routes.values().forEach(subscription -> subscription.listeners.clear());
            this.routes.clear();
            existing = this.executor;
        }
        if (existing != null) {
            this.context.getExecutorServiceManager().shutdown(existing);
        }
    }

    private void schedule(final String target) throws KuraException {
        try {
            if (this.executor == null) {
                this.executor = this.context.getExecutorServiceManager().newThreadPool(this,
                        "CamelCloudSubscriptions", 0, 1);
            }
            final ExecutorService current = this.executor;
            // Camel may still be starting when its startup notification is delivered.
            this.context.addStartupListener((context, alreadyStarted) -> {
                if (!this.closed) {
                    current.submit(() -> reconcile(target));
                }
            });
        } catch (final Exception e) {
            throw new KuraException(KuraErrorCode.SUBSCRIPTION_ERROR, e);
        }
    }

    private void reconcile(final String target) {
        final Subscription subscription = this.routes.get(target);
        if (this.closed || subscription == null) {
            return;
        }
        try {
            if (!subscription.listeners.isEmpty()) {
                if (this.context.getRoute(subscription.id) == null) {
                    this.context.addRoutes(new RouteBuilder() {
                        @Override
                        public void configure() {
                            from(target).routeId(subscription.id).process(exchange -> {
                                for (final Processor listener : subscription.listeners.values()) {
                                    try {
                                        listener.process(exchange);
                                    } catch (final Exception e) {
                                        logger.warn("A Camel cloud subscriber failed to process a message", e);
                                    }
                                }
                            });
                        }
                    });
                }
            } else if (!shuttingDown()) {
                if (this.context.getRoute(subscription.id) != null) {
                    this.context.getRouteController().stopRoute(subscription.id);
                    this.context.removeRoute(subscription.id);
                }
                synchronized (this) {
                    if (subscription.listeners.isEmpty()) {
                        this.routes.remove(target, subscription);
                    }
                }
            }
        } catch (final Exception e) {
            logger.warn("Unable to update Camel cloud subscription route {}", subscription.id, e);
        }
    }

    private boolean shuttingDown() {
        return this.context.getShutdownStrategy() instanceof DefaultShutdownStrategy strategy
                && strategy.getCurrentShutdownTaskFuture() != null;
    }

    private static final class Subscription {
        private final String id = "kura-cloud-subscription-" + UUID.randomUUID();
        private final Map<Object, Processor> listeners = new ConcurrentHashMap<>();
    }
}
