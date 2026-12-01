/*******************************************************************************
 * Copyright (c) 2016, 2020 Red Hat Inc and others
 * 
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 * 
 * SPDX-License-Identifier: EPL-2.0
 * 
 * Contributors:
 *  Red Hat Inc
 *  Eurotech
 *******************************************************************************/
package org.eclipse.kura.camel.cloud.factory.internal;

import static org.eclipse.kura.camel.component.Configuration.asBoolean;
import static org.eclipse.kura.camel.component.Configuration.asString;

import java.util.Map;

import org.eclipse.kura.KuraException;
import org.eclipse.kura.KuraErrorCode;
import org.eclipse.kura.camel.camelcloud.CamelCloudService;
import org.eclipse.kura.camel.camelcloud.DefaultCamelCloudService;
import org.eclipse.kura.cloud.CloudClient;
import org.eclipse.kura.configuration.ConfigurableComponent;
import org.osgi.framework.FrameworkUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A Kura component which takes care of creating a {@link CloudService} based in Apache Camel
 * <p>
 * This component does not directly register as {@link CloudService}, but can be managed
 * through the Kura configuration system and will forward this configuration to the
 * {@link XmlCamelCloudService} which will take care of the lifecycle of the Camel context.
 * </p>
 */
public class CamelFactory implements ConfigurableComponent, CamelCloudService {

    private static final Logger logger = LoggerFactory.getLogger(CamelFactory.class);

    private volatile XmlCamelCloudService service;

    private ServiceConfiguration configuration;

    public void activate(final Map<String, Object> properties) throws Exception {
        setFromProperties(properties);
    }

    public void modified(final Map<String, Object> properties) throws Exception {
        setFromProperties(properties);
    }

    private void setFromProperties(final Map<String, Object> properties) throws Exception {

        final ServiceConfiguration serviceConfiguration = new ServiceConfiguration();
        serviceConfiguration.setXml(asString(properties, "xml"));
        serviceConfiguration.setInitCode(asString(properties, "initCode"));
        serviceConfiguration.setEnableJmx(asBoolean(properties, "enableJmx", true));
        serviceConfiguration.setScriptEngineName(asString(properties, "scriptEngineName"));

        createService(serviceConfiguration, properties);
    }

    public void deactivate() {
        final XmlCamelCloudService previous = this.service;
        this.service = null;
        if (previous != null) {
            try {
                previous.stop();
            } catch (Exception e) {
                logger.warn("Failed to stop", e);
            }
        }
    }

    private void createService(final ServiceConfiguration configuration, final Map<String, Object> properties)
            throws Exception {

        if (this.configuration == configuration) {
            // null to null?
            return;
        }
        if (this.configuration != null && this.configuration.equals(configuration)) {
            if (this.service != null) {
                this.service.updateRegistration(properties);
            }
            return;
        }

        // stop old service

        if (this.service != null) {
            final XmlCamelCloudService previous = this.service;
            this.service = null;
            previous.stop();
        }

        // start new service
        if (configuration.isValid()) {
            final XmlCamelCloudService next = new XmlCamelCloudService(
                    FrameworkUtil.getBundle(CamelFactory.class).getBundleContext(),
                    configuration, properties);
            try {
                next.start();
            } catch (final Exception e) {
                try {
                    next.stop();
                } catch (final Exception cleanup) {
                    e.addSuppressed(cleanup);
                }
                throw e;
            }
            this.service = next;
        }

        this.configuration = configuration;
    }

    @Override
    public CloudClient newCloudClient(String appId) throws KuraException {
        return requireService().newCloudClient(appId);
    }

    @Override
    public String[] getCloudApplicationIdentifiers() {
        final var current = this.service;
        return current == null ? new String[0] : current.getService().getCloudApplicationIdentifiers();
    }

    @Override
    public boolean isConnected() {
        final var current = this.service;
        return current != null && current.getService().isConnected();
    }

    @Override
    public void registerBaseEndpoint(String applicationId, String baseEndpoint) {
        final var current = this.service;
        if (current == null) {
            throw new IllegalStateException("Camel cloud service is unavailable");
        }
        current.getService().registerBaseEndpoint(applicationId, baseEndpoint);
    }

    @Override
    public void release(String applicationId) {
        final var current = this.service;
        if (current != null) {
            current.getService().release(applicationId);
        }
    }

    private DefaultCamelCloudService requireService() throws KuraException {
        final var current = this.service;
        if (current == null) {
            throw new KuraException(KuraErrorCode.SERVICE_UNAVAILABLE);
        }
        return current.getService();
    }
}
