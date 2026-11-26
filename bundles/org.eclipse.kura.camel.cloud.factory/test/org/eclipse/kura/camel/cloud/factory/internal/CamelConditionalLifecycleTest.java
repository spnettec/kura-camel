package org.eclipse.kura.camel.cloud.factory.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.eclipse.kura.*;
import org.eclipse.kura.configuration.*;
import org.eclipse.kura.configuration.ConfigurationRevisionService.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CamelConditionalLifecycleTest {
    static final String PID="camel.owned", REV="a".repeat(64), FACTORY=CamelCloudServiceFactory.CLOUD_SERVICE_FACTORY_PID;
    ConfigurationService service=mock(ConfigurationService.class,withSettings().extraInterfaces(ConfigurationRevisionService.class));
    ConfigurationRevisionService revisions=(ConfigurationRevisionService)service;
    CamelCloudServiceFactory factory=new CamelCloudServiceFactory();
    CamelConditionalLifecycleTest(){factory.setConfigurationService(service);}
    Read view(String pid,String factory,String token) {
        var configuration=mock(ComponentConfiguration.class);when(configuration.getPid()).thenReturn(pid);
        when(configuration.getConfigurationProperties()).thenReturn(Map.of("service.factoryPid",factory));
        return new Read(configuration,token);
    }
    @Test void nativeSingleMemberReadKeepsTheOriginalPairedView()throws Exception {
        var paired=view(PID,FACTORY,REV);when(revisions.readRevision(PID)).thenReturn(paired);
        var actual=factory.readConfigurationForEditing(PID);assertEquals(Set.of(PID),actual.keySet());assertSame(paired,actual.get(PID));
        assertThrows(UnsupportedOperationException.class,()->actual.clear());verify(revisions,times(1)).readRevision(PID);
    }
    @Test void foreignFactoryOrPidCannotBeReadAsAnOwnedCamelStack()throws Exception {
        for(boolean otherFactory:new boolean[]{false,true}) {
            doReturn(view(otherFactory?PID:"foreign",otherFactory?"foreign.factory":FACTORY,REV)).when(revisions).readRevision(PID);
            assertEquals(Reason.CONFLICT,assertThrows(Rejected.class,()->factory.readConfigurationForEditing(PID)).getReason());
        }
    }
    @Test void creationHasOneCoreAbsencePlanWithXmlAndCommonFieldsNoExtraMembers()throws Exception {
        assertEquals(Set.of(PID),factory.createConfigurationIfAbsent(PID,"Name","Description"));
        @SuppressWarnings("unchecked") ArgumentCaptor<List<Creation>> creations=ArgumentCaptor.forClass(List.class);
        verify(revisions).applyConfigurationPlanIfUnchanged(eq(List.of()),creations.capture(),eq(Set.of()),eq(Map.of()));
        assertEquals(1,creations.getValue().size());Creation item=creations.getValue().get(0);
        assertEquals(PID,item.pid());assertEquals(FACTORY,item.factoryPid());
        assertEquals("Name",item.properties().get(ConfigurationService.KURA_CLOUD_FACTORY_NAME));
        assertEquals("Description",item.properties().get(ConfigurationService.KURA_CLOUD_FACTORY_DESC));
        assertEquals("<routes xmlns=\"http://camel.apache.org/schema/spring\"></routes>",item.properties().get("xml"));
        verify(service,never()).createFactoryConfiguration(anyString(),anyString(),anyMap(),anyBoolean());
    }
    @Test void failedCreationIsNotRetriedOrCompensated()throws Exception {
        doThrow(new KuraException(KuraErrorCode.CONFIGURATION_UPDATE)).when(revisions)
            .applyConfigurationPlanIfUnchanged(anyList(),anyList(),anySet(),anyMap());
        assertThrows(KuraException.class,()->factory.createConfigurationIfAbsent(PID,null,null));
        verify(revisions,times(1)).applyConfigurationPlanIfUnchanged(anyList(),anyList(),anySet(),anyMap());
        verify(service,never()).deleteFactoryConfiguration(anyString(),anyBoolean());
    }
    @Test void deletionCarriesOriginalTokenAndStrongFactoryReferenceGuard()throws Exception {
        doReturn(view(PID,FACTORY,REV)).when(revisions).readRevision(PID);var expected=new HashMap<>(Map.of(PID,REV));
        factory.deleteConfigurationIfUnchanged(PID,expected);var guard=ArgumentCaptor.forClass(DeletionGuard.class);
        verify(revisions).applyConfigurationPlanIfUnchanged(eq(List.of()),eq(List.of()),eq(Set.of(PID)),eq(expected),guard.capture());
        assertEquals(Map.of(PID,FACTORY),guard.getValue().factoryPids());
        assertEquals(Set.of("cloud.endpoint.service.pid","cloud.service.pid"),guard.getValue().pidReferenceProperties());
        verify(revisions,never()).applyConfigurationPlanIfUnchanged(anyList(),anyList(),anySet(),anyMap());
        verify(service,never()).deleteFactoryConfiguration(anyString(),anyBoolean());
    }
    @Test void staleOrWrongMembershipNeverDispatchesDeletion()throws Exception {
        doReturn(view(PID,FACTORY,REV)).when(revisions).readRevision(PID);
        assertEquals(Reason.CONFLICT,assertThrows(Rejected.class,()->factory.deleteConfigurationIfUnchanged(PID,Map.of(PID,"b".repeat(64)))).getReason());
        assertEquals(Reason.INVALID_ARGUMENT,assertThrows(Rejected.class,()->factory.deleteConfigurationIfUnchanged(PID,Map.of("other",REV))).getReason());
        verify(revisions,never()).applyConfigurationPlanIfUnchanged(anyList(),anyList(),anySet(),anyMap(),any());
    }
    @Test void oldConfigurationProviderRejectsWithoutLegacyFallback()throws Exception {
        var old=mock(ConfigurationService.class);factory.setConfigurationService(old);
        assertEquals(Reason.UNSUPPORTED,assertThrows(Rejected.class,()->factory.createConfigurationIfAbsent(PID,null,null)).getReason());
        assertEquals(Reason.UNSUPPORTED,assertThrows(Rejected.class,()->factory.readConfigurationForEditing(PID)).getReason());
        verifyNoInteractions(old);
    }
    @Test void invalidRootIsRejectedBeforeObtainingRevisionProvider() {
        for(String pid:new String[]{null,""," ","p".repeat(1025)})assertEquals(Reason.INVALID_ARGUMENT,
            assertThrows(Rejected.class,()->factory.createConfigurationIfAbsent(pid,null,null)).getReason());
        verifyNoInteractions(service);
    }
}
