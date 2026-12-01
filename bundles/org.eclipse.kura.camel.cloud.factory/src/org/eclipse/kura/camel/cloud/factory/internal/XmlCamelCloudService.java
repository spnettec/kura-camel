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
 *******************************************************************************/
package org.eclipse.kura.camel.cloud.factory.internal;

import static org.eclipse.kura.camel.utils.CamelContexts.scriptInitCamelContext;

import java.io.ByteArrayInputStream;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.Map;
import java.util.Optional;

import javax.script.ScriptException;

import org.apache.camel.CamelContext;
import org.apache.camel.model.RoutesDefinition;
import org.apache.camel.spi.SupervisingRouteController;
import org.apache.camel.support.SimpleRegistry;
import org.apache.camel.xml.in.ModelParser;
import org.eclipse.kura.camel.bean.PayloadFactory;
import org.eclipse.kura.camel.camelcloud.DefaultCamelCloudService;
import org.eclipse.kura.camel.cloud.KuraCloudComponent;
import org.eclipse.kura.camel.runner.OsgiDefaultKuraCamelContext;
import org.eclipse.kura.cloudconnection.CloudConnectionManager;
import org.eclipse.kura.cloudconnection.CloudEndpoint;
import org.eclipse.kura.cloudconnection.factory.CloudConnectionFactory;
import org.eclipse.kura.configuration.ConfigurationService;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.cm.ConfigurationAdmin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Manages a Camel context and the OSGi registration of its {@link DefaultCamelCloudService}.
 */
public class XmlCamelCloudService {

    private static final Logger logger = LoggerFactory.getLogger(XmlCamelCloudService.class);

    private final BundleContext context;

    private final ServiceConfiguration configuration;

    private DefaultCamelCloudService service;

    public DefaultCamelCloudService getService() {
        return this.service;
    }

    private OsgiDefaultKuraCamelContext router;
    private Hashtable<String, Object> registrationProperties;
    private ServiceRegistration<?> registration;

    public XmlCamelCloudService(final BundleContext context, final ServiceConfiguration configuration,
            final Map<String, Object> properties) {
        this.context = context;
        this.configuration = configuration;
        this.registrationProperties = endpointProperties(properties);
    }

    public void start() throws Exception {

        // new registry

        final SimpleRegistry simpleRegistry = new SimpleRegistry();
        Map<Class<?>, Object> mapClass = new HashMap<>();
        mapClass.put(PayloadFactory.class, new PayloadFactory());
        simpleRegistry.put("payloadFactory", mapClass);

        // new router

        this.router = new OsgiDefaultKuraCamelContext(this.context, simpleRegistry);

        if (!this.configuration.isEnableJmx()) {
            this.router.disableJMX();
        }
        SupervisingRouteController src = this.router.getRouteController().supervising();
        src.setBackOffDelay(5000);
        src.setBackOffMaxAttempts(3);
        src.setInitialDelay(1000);
        src.setThreadPoolSize(2);
        // call init code

        callInitCode(this.router);

        // new cloud service

        this.service = new DefaultCamelCloudService(this.router);

        // set up

        final KuraCloudComponent cloudComponent = new KuraCloudComponent(this.router, this.service);
        this.router.addComponent("kura-cloud", cloudComponent);

        ModelParser parser = new ModelParser(new ByteArrayInputStream(this.configuration.getXml().getBytes()));
        Optional<RoutesDefinition> value = parser.parseRoutesDefinition();

        if (value.isPresent()) {
            this.router.addRouteDefinitions(value.get().getRoutes());
        }

        // start

        logger.debug("Starting router...");
        this.router.start();
        this.registration = this.context.registerService(
                new String[] { CloudEndpoint.class.getName(), CloudConnectionManager.class.getName() },
                this.service, this.registrationProperties);
    }

    public void stop() throws Exception {
        try {
            if (this.registration != null) {
                this.registration.unregister();
                this.registration = null;
            }
        } finally {
            try {
                if (this.service != null) {
                    this.service.dispose();
                }
            } finally {
                if (this.router != null) {
                    this.router.stop();
                    this.router = null;
                }
            }
        }
    }

    void updateRegistration(final Map<String, Object> properties) {
        final Hashtable<String, Object> updated = endpointProperties(properties);
        if (this.registration != null && !updated.equals(this.registrationProperties)) {
            this.registration.setProperties(updated);
            this.registrationProperties = updated;
        }
    }

    private static Hashtable<String, Object> endpointProperties(final Map<String, Object> properties) {
        final Object pid = properties.get(ConfigurationService.KURA_SERVICE_PID);
        if (!(pid instanceof String value) || value.isBlank()) {
            throw new IllegalArgumentException("Camel cloud instance requires a Kura service PID");
        }
        final var result = new Hashtable<String, Object>();
        result.put(ConfigurationService.KURA_SERVICE_PID, pid);
        result.put(Constants.SERVICE_PID, pid);
        result.put(ConfigurationAdmin.SERVICE_FACTORYPID, CamelCloudServiceFactory.CLOUD_SERVICE_FACTORY_PID);
        result.put(CloudConnectionFactory.KURA_CLOUD_CONNECTION_FACTORY_PID,
                CamelCloudServiceFactory.CLOUD_SERVICE_FACTORY_PID);
        for (String key : new String[] { ConfigurationService.KURA_CLOUD_FACTORY_NAME,
                ConfigurationService.KURA_CLOUD_FACTORY_DESC, Constants.SERVICE_RANKING }) {
            final Object valueToPublish = properties.get(key);
            if (valueToPublish != null) {
                result.put(key, valueToPublish);
            }
        }
        return result;
    }

    private void callInitCode(final CamelContext router) throws ScriptException {
        scriptInitCamelContext(router, this.configuration.getInitCode(), this.configuration.getScriptEngineName(),
                XmlCamelCloudService.class.getClassLoader());
    }

}
