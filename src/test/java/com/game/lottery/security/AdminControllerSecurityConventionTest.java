package com.game.lottery.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.ClassUtils;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Admin endpoints are protected by two independent layers: the URL rule in {@code SecurityConfig} and a class-level
 * {@code @PreAuthorize("hasRole('ADMIN')")}. This convention test (plain JUnit, no Spring context) keeps the second
 * layer from being forgotten on new controllers.
 */
class AdminControllerSecurityConventionTest {

    private static final String CONTROLLER_PACKAGE = "com.game.lottery.controller";
    private static final String ADMIN_PREFIX = "/api/v1/admin";
    private static final String ADMIN_EXPRESSION = "hasRole('ADMIN')";

    @Test
    void adminControllers_shouldHaveClassLevelAdminPreAuthorize() {
        List<Class<?>> adminControllers = controllers().stream()
                .filter(c -> classPaths(c).stream().anyMatch(AdminControllerSecurityConventionTest::isAdminPath))
                .toList();

        assertThat(adminControllers).as("admin controllers found in " + CONTROLLER_PACKAGE).isNotEmpty();

        List<String> violations = adminControllers.stream()
                .filter(c -> {
                    PreAuthorize preAuthorize = c.getAnnotation(PreAuthorize.class);
                    return preAuthorize == null || !ADMIN_EXPRESSION.equals(preAuthorize.value());
                })
                .map(Class::getName)
                .toList();

        assertThat(violations).as("admin controllers without class-level @PreAuthorize(\"" + ADMIN_EXPRESSION + "\")")
                .isEmpty();
    }

    @Test
    void nonAdminControllers_shouldNotExposeAdminPaths() {
        List<String> violations = new ArrayList<>();

        for (Class<?> controller : controllers()) {
            List<String> classPaths = classPaths(controller);
            if (classPaths.stream().anyMatch(AdminControllerSecurityConventionTest::isAdminPath)) {
                continue;
            }
            List<String> prefixes = classPaths.isEmpty() ? List.of("") : classPaths;
            for (Method method : controller.getDeclaredMethods()) {
                RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
                if (mapping == null) {
                    continue;
                }
                for (String prefix : prefixes) {
                    for (String methodPath : pathsOf(mapping)) {
                        String fullPath = join(prefix, methodPath);
                        if (isAdminPath(fullPath)) {
                            violations.add(controller.getName() + "#" + method.getName() + " -> " + fullPath);
                        }
                    }
                }
            }
        }

        assertThat(violations).as("admin paths must live in admin controllers (class-level " + ADMIN_PREFIX + ")")
                .isEmpty();
    }

    private static List<Class<?>> controllers() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        return scanner.findCandidateComponents(CONTROLLER_PACKAGE).stream()
                .map(BeanDefinition::getBeanClassName)
                .<Class<?>>map(name -> ClassUtils.resolveClassName(name, ClassUtils.getDefaultClassLoader()))
                .toList();
    }

    private static List<String> classPaths(Class<?> controller) {
        RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping.class);
        return mapping == null ? List.of() : pathsOf(mapping);
    }

    private static List<String> pathsOf(RequestMapping mapping) {
        String[] paths = mapping.path().length > 0 ? mapping.path() : mapping.value();
        return paths.length == 0 ? List.of("") : Arrays.asList(paths);
    }

    private static String join(String prefix, String path) {
        return Stream.of(prefix, path)
                .filter(p -> !p.isEmpty())
                .map(p -> p.startsWith("/") ? p : "/" + p)
                .reduce("", String::concat);
    }

    private static boolean isAdminPath(String path) {
        String normalized = path.startsWith("/") ? path : "/" + path;
        return normalized.equals(ADMIN_PREFIX) || normalized.startsWith(ADMIN_PREFIX + "/");
    }
}
