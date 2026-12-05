package io.quarkiverse.tekton.deployment.devservices;

import java.util.Map;

import io.quarkiverse.tekton.deployment.TektonProcessor;
import io.quarkus.deployment.IsNormal;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.annotations.BuildSteps;
import io.quarkus.deployment.builditem.DevServicesResultBuildItem;
import io.quarkus.deployment.dev.devservices.DevServicesConfig;
import io.quarkus.kubernetes.client.spi.KubernetesDevServiceRequestBuildItem;

@BuildSteps(onlyIfNot = IsNormal.class, onlyIf = { DevServicesConfig.Enabled.class })
public class TektonExtensionProcessor {

    // Configuration exposed by the Kubernetes dev service once its cluster is started
    private static final String KUBERNETES_CLIENT_API_SERVER_URL = "quarkus.kubernetes-client.api-server-url";
    private static final String KUBERNETES_CLIENT_CA_CERT_DATA = "quarkus.kubernetes-client.ca-cert-data";
    private static final String KUBERNETES_CLIENT_CLIENT_CERT_DATA = "quarkus.kubernetes-client.client-cert-data";
    private static final String KUBERNETES_CLIENT_CLIENT_KEY_DATA = "quarkus.kubernetes-client.client-key-data";
    private static final String KUBERNETES_CLIENT_CLIENT_KEY_ALGO = "quarkus.kubernetes-client.client-key-algo";

    @BuildStep(onlyIfNot = IsNormal.class, onlyIf = { DevServicesConfig.Enabled.class })
    void requestKube(TektonDevServiceConfig config,
            BuildProducer<KubernetesDevServiceRequestBuildItem> kubeDevServiceRequest) {
        if (config.enabled()) {
            kubeDevServiceRequest.produce(
                    // Specify the type of the kind test container to launch and enable its launch
                    new KubernetesDevServiceRequestBuildItem(config.clusterType()));
        }
    }

    /**
     * Registers the Tekton dev service. Tekton is installed once the cluster of the Kubernetes dev service is started,
     * as its connection details only become available at that moment.
     */
    @BuildStep
    public void deployTekton(
            TektonDevServiceConfig tektonConfig,
            BuildProducer<DevServicesResultBuildItem> devServicesResultBuildItem,
            BuildProducer<TektonDevServiceInfoBuildItem> tektonDevServiceInfoBuildItemBuildProducer) {

        if (!tektonConfig.enabled()) {
            return;
        }

        tektonDevServiceInfoBuildItemBuildProducer.produce(
                new TektonDevServiceInfoBuildItem(
                        tektonConfig.hostName(),
                        Integer.parseInt(tektonConfig.hostPort())));

        devServicesResultBuildItem.produce(DevServicesResultBuildItem.<TektonDevService> owned()
                .feature(TektonProcessor.FEATURE)
                .serviceConfig(new TektonDevServiceCfg(
                        tektonConfig.version(),
                        tektonConfig.controllerNamespace(),
                        tektonConfig.clusterType(),
                        tektonConfig.hostName(),
                        tektonConfig.hostPort(),
                        tektonConfig.ingress().version(),
                        tektonConfig.ingress().portForwardEnabled()))
                .startable(() -> new TektonDevService(tektonConfig))
                .dependsOnConfig(KUBERNETES_CLIENT_API_SERVER_URL, TektonDevService::setApiServerUrl)
                .dependsOnConfig(KUBERNETES_CLIENT_CA_CERT_DATA, TektonDevService::setCaCertData)
                .dependsOnConfig(KUBERNETES_CLIENT_CLIENT_CERT_DATA, TektonDevService::setClientCertData)
                .dependsOnConfig(KUBERNETES_CLIENT_CLIENT_KEY_DATA, TektonDevService::setClientKeyData)
                .dependsOnConfig(KUBERNETES_CLIENT_CLIENT_KEY_ALGO, TektonDevService::setClientKeyAlgo)
                // Passed to the application consuming the extension: where Tekton is installed and how to reach the cluster
                .configProvider(tekton -> Map.of(
                        "quarkus.tekton.devservices.controller-namespace", tekton.getControllerNamespace(),
                        "quarkus.tekton.devservices.kube-config", tekton.getKubeConfig()))
                .build());
    }

    /**
     * The settings identifying a Tekton installation: the dev service is only restarted when one of them changes.
     */
    private record TektonDevServiceCfg(String version, String controllerNamespace, String clusterType, String hostName,
            String hostPort, String ingressVersion, boolean portForwardEnabled) {
    }
}
