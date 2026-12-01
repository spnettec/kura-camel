/*******************************************************************************
 * Copyright (c) 2017, 2020 Eurotech and/or its affiliates and others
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
package org.eclipse.kura.camel.cloud;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.mockito.Mockito.mock;

import org.apache.camel.CamelContext;
import org.apache.camel.Component;
import org.eclipse.kura.cloud.CloudService;
import org.eclipse.kura.cloudconnection.CloudEndpoint;
import org.junit.jupiter.api.Test;

public class KuraCloudComponentResolverTest {

    @Test
    public void testResolveComponentWrongName() throws Exception {
        KuraCloudComponentResolver resolver = new KuraCloudComponentResolver();
        String name = "test";
        CamelContext context = null;

        Component component = resolver.resolveComponent(name, context);

        assertNull(component);
    }

    @Test
    public void testResolveComponent() throws Exception {
        KuraCloudComponentResolver resolver = new KuraCloudComponentResolver();
        String name = KuraCloudComponent.DEFAULT_NAME;
        CamelContext context = null;

        Component component = resolver.resolveComponent(name, context);

        assertNotNull(component);
        assertNull(component.getCamelContext());
    }

    @Test
    public void testResolveCloudEndpointWhenLegacyServiceIsUnavailable() throws Exception {
        KuraCloudComponentResolver resolver = new KuraCloudComponentResolver();
        CloudEndpoint endpoint = mock(CloudEndpoint.class);
        CloudService legacy = mock(CloudService.class);
        String name = KuraCloudComponent.DEFAULT_NAME;

        resolver.setCloudEndpoint(endpoint);
        assertSame(endpoint, ((KuraCloudComponent) resolver.resolveComponent(name, null)).getCloudEndpoint());

        resolver.setCloudService(legacy);
        resolver.unsetCloudService(mock(CloudService.class));
        assertNotSame(endpoint, ((KuraCloudComponent) resolver.resolveComponent(name, null)).getCloudEndpoint());

        resolver.unsetCloudService(legacy);
        assertSame(endpoint, ((KuraCloudComponent) resolver.resolveComponent(name, null)).getCloudEndpoint());
    }

}
