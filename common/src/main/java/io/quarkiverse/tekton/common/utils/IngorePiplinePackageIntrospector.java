package io.quarkiverse.tekton.common.utils;

import tools.jackson.databind.cfg.MapperConfig;
import tools.jackson.databind.introspect.AnnotatedClass;
import tools.jackson.databind.introspect.AnnotatedMember;
import tools.jackson.databind.introspect.JacksonAnnotationIntrospector;

public class IngorePiplinePackageIntrospector extends JacksonAnnotationIntrospector {

    @Override
    public Boolean isIgnorableType(MapperConfig<?> config, AnnotatedClass ac) {
        Class<?> clazz = ac.getRawType();
        Package classPackage = clazz.getPackage();

        // For example, ignore classes in the 'com.example.ignoreme' package:
        if (classPackage != null && classPackage.getName().startsWith("io.fabric8.tekton")) {
            System.out.println("Ignoring class: " + clazz.getName());
            return true;
        }

        // Fallback to default behavior:
        return super.isIgnorableType(config, ac);
    }

    @Override
    public boolean hasIgnoreMarker(MapperConfig<?> config, AnnotatedMember m) {
        Class<?> clazz = m.getRawType();
        Package classPackage = clazz.getPackage();

        // For example, ignore classes in the 'com.example.ignoreme' package:
        if (classPackage != null && classPackage.getName().startsWith("io.fabric8.tekton")) {
            System.out.println("Ignoring class: " + clazz.getName());
            return true;
        }

        // Fallback to default behavior:
        return super.hasIgnoreMarker(config, m);
    }

}
