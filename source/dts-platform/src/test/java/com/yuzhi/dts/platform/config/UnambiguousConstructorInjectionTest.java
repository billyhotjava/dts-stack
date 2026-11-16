package com.yuzhi.dts.platform.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.beans.Introspector;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.stereotype.Component;

/**
 * Catches "expected single matching bean but found 2" without starting the context: a scanned component whose
 * constructor asks for a DTS interface that two scanned components implement fails at startup unless one of them is
 * {@code @Primary}, the parameter carries {@code @Qualifier}, or the parameter name equals one bean name.
 * (dts-platform failed to start on v2.2.4 at dac8e78ec for exactly this reason.) Conditional or profile beans are
 * skipped because only one of them may be active.
 */
class UnambiguousConstructorInjectionTest {

    private static final String BASE_PACKAGE = "com.yuzhi.dts.platform";

    @Test
    void everyConstructorDependencyOnADtsInterfaceResolvesToOneBean() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(true);
        List<Class<?>> components = new ArrayList<>();
        for (BeanDefinition definition : scanner.findCandidateComponents(BASE_PACKAGE)) {
            Class<?> type = Class.forName(definition.getBeanClassName(), false, getClass().getClassLoader());
            if (!type.isInterface() && !Modifier.isAbstract(type.getModifiers())) {
                components.add(type);
            }
        }
        assertThat(components).as("component scan found nothing; the guard would be vacuous").hasSizeGreaterThan(50);

        List<String> ambiguous = new ArrayList<>();
        for (Class<?> component : components) {
            Constructor<?> constructor = injectionConstructor(component);
            if (constructor == null) {
                continue;
            }
            for (Parameter parameter : constructor.getParameters()) {
                Class<?> wanted = parameter.getType();
                if (!wanted.isInterface() || !wanted.getName().startsWith("com.yuzhi.dts.")) {
                    continue;
                }
                List<Class<?>> candidates = components.stream().filter(wanted::isAssignableFrom).toList();
                if (candidates.size() > 1 && !resolvable(parameter, candidates)) {
                    ambiguous.add(
                        component.getName() + "(" + parameter.getName() + ": " + wanted.getSimpleName() + ") -> " +
                        candidates.stream().map(Class::getSimpleName).toList()
                    );
                }
            }
        }
        assertThat(ambiguous).as("constructor parameters with more than one matching bean").isEmpty();
    }

    private static Constructor<?> injectionConstructor(Class<?> type) {
        Constructor<?>[] constructors = type.getDeclaredConstructors();
        if (constructors.length == 1) {
            return constructors[0];
        }
        return Arrays.stream(constructors).filter(c -> c.isAnnotationPresent(Autowired.class)).findFirst().orElse(null);
    }

    private static boolean resolvable(Parameter parameter, List<Class<?>> candidates) {
        if (MergedAnnotations.from(parameter).isPresent(Qualifier.class)) {
            return true;
        }
        if (candidates.stream().anyMatch(UnambiguousConstructorInjectionTest::conditional)) {
            return true;
        }
        if (candidates.stream().filter(c -> c.isAnnotationPresent(Primary.class)).count() == 1) {
            return true;
        }
        return parameter.isNamePresent() && candidates.stream().map(UnambiguousConstructorInjectionTest::beanName).anyMatch(parameter.getName()::equals);
    }

    private static boolean conditional(Class<?> type) {
        MergedAnnotations annotations = MergedAnnotations.from(type, MergedAnnotations.SearchStrategy.TYPE_HIERARCHY);
        return annotations.isPresent(Conditional.class) || annotations.isPresent(Profile.class);
    }

    private static String beanName(Class<?> type) {
        String declared = MergedAnnotations.from(type).get(Component.class).getValue("value", String.class).orElse("");
        return declared.isEmpty() ? Introspector.decapitalize(type.getSimpleName()) : declared;
    }
}
