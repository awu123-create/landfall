package com.landfall.common.openapi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.core.util.Separators;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.configuration.SpringDocSpecPropertiesConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.objenesis.SpringObjenesis;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RestController;

/**
 * 免容器 OpenAPI 3 契约导出与校验入口。
 *
 * <p>扫描生产代码中的全部 {@link RestController} 并经 {@link SpringObjenesis} 零依赖实例化，
 * 供 SpringDoc 解析路由与 DTO 元数据，无需连接 PostgreSQL/Redis 或为业务依赖编写测试桩。
 */
@SpringBootTest(
        classes = OpenApiContractExportTest.OpenApiExportContext.class,
        webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@TestPropertySource(
        properties = {"springdoc.api-docs.path=/v3/api-docs", "springdoc.override-with-generic-response=false"})
class OpenApiContractExportTest {

    private static final String PRODUCTION_ROOT = "com.landfall";
    private static final String OUTPUT_PROPERTY = "landfall.openapi.output";

    private static final ObjectMapper CANONICAL_MAPPER = JsonMapper.builder()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();

    private static final DefaultPrettyPrinter LF_PRETTY_PRINTER = new DefaultPrettyPrinter(
                    Separators.createDefaultInstance()
                            .withObjectFieldValueSpacing(Separators.Spacing.AFTER)
                            .withObjectEmptySeparator("")
                            .withArrayEmptySeparator(""))
            .withObjectIndenter(new DefaultIndenter("  ", "\n"))
            .withArrayIndenter(new DefaultIndenter("  ", "\n"));

    private final MockMvc mockMvc;

    @Autowired
    OpenApiContractExportTest(MockMvc mockMvc) {
        this.mockMvc = mockMvc;
    }

    @Test
    void openApiDocs_rendersCanonicalContractAndExportsWhenRequested() throws Exception {
        String rawJson = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);

        JsonNode parsed = CANONICAL_MAPPER.readTree(rawJson);
        if (parsed instanceof ObjectNode root) {
            // MockMvc 默认注入本地占位 servers，移除以保持契约文件与运行主机解耦。
            root.remove("servers");
            sortTagsByName(root);
        }

        assertEquals("Landfall API", parsed.at("/info/title").asText());
        assertEquals("v1", parsed.at("/info/version").asText());
        assertTrue(parsed.at("/components/securitySchemes/" + OpenApiConfig.BEARER_SCHEME_NAME)
                .isObject());
        assertFalse(parsed.at("/paths").isEmpty(), "expected production controllers in OpenAPI paths");
        assertTrue(parsed.at("/paths").has("/api/v1/public/health"));
        assertTrue(parsed.at("/paths").has("/api/v1/auth/login"));
        assertTrue(parsed.at("/paths").has("/api/v1/admin/comments"), "应包含新增的后台评论治理路由");
        JsonNode adminTagsPath = parsed.get("paths").get("/api/v1/admin/tags/{tagId}");
        assertTrue(adminTagsPath != null && adminTagsPath.has("delete"), "后台标签删除路由仍在");
        assertFalse(adminTagsPath != null && adminTagsPath.has("put"), "后台标签改名接口已下线，不应再暴露 PUT 路由");
        assertEquals(
                "#/components/schemas/PermissionTreeNodeResp",
                parsed.at("/components/schemas/PermissionTreeNodeResp/properties/children/items/$ref")
                        .asText());

        // 同一 Tag name 的 description 全局唯一：springdoc 聚合后 tags 数组内不允许任何重复名称。
        JsonNode tagsNode = parsed.get("tags");
        assertTrue(tagsNode instanceof ArrayNode, "OpenAPI 顶层应声明 tags 数组");
        List<String> tagNames = new ArrayList<>();
        tagsNode.forEach(tag -> tagNames.add(tag.path("name").asText()));
        List<String> duplicatedNames = tagNames.stream()
                .distinct()
                .filter(name -> tagNames.stream().filter(name::equals).count() > 1)
                .toList();
        assertEquals(List.of(), duplicatedNames, "tags 数组内 Tag 名必须全局唯一");
        assertTrue(tagNames.contains("admin-comments"), "应注册后台评论治理 Tag: " + tagNames);

        String outputPath = System.getProperty(OUTPUT_PROPERTY);
        if (outputPath != null && !outputPath.isBlank()) {
            Path target = Path.of(outputPath).toAbsolutePath().normalize();
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Object canonicalTree = CANONICAL_MAPPER.treeToValue(parsed, Object.class);
            String formatted = CANONICAL_MAPPER.writer(LF_PRETTY_PRINTER).writeValueAsString(canonicalTree) + "\n";
            Files.writeString(target, formatted, StandardCharsets.UTF_8);
        }
    }

    private static void sortTagsByName(ObjectNode root) {
        JsonNode tagsNode = root.get("tags");
        if (!(tagsNode instanceof ArrayNode tagsArray)) {
            return;
        }
        List<JsonNode> sorted = new ArrayList<>();
        tagsArray.forEach(sorted::add);
        sorted.sort(Comparator.comparing(node -> node.path("name").asText("")));
        ArrayNode normalized = CANONICAL_MAPPER.createArrayNode();
        sorted.forEach(normalized::add);
        root.set("tags", normalized);
    }

    @Configuration
    @Import(OpenApiConfig.class)
    @ImportAutoConfiguration({
        JacksonAutoConfiguration.class,
        HttpMessageConvertersAutoConfiguration.class,
        WebMvcAutoConfiguration.class,
        SpringDocConfigProperties.class,
        SpringDocSpecPropertiesConfiguration.class,
        SpringDocConfiguration.class,
        SpringDocWebMvcConfiguration.class
    })
    static class OpenApiExportContext {

        @Bean
        static BeanDefinitionRegistryPostProcessor productionRestControllersRegistrar() {
            return new ProductionControllerRegistrar();
        }
    }

    private static final class ProductionControllerRegistrar implements BeanDefinitionRegistryPostProcessor {

        private static final SpringObjenesis OBJENESIS = new SpringObjenesis();

        @Override
        public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
            JavaClasses productionClasses = new ClassFileImporter()
                    .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                    .importPackages(PRODUCTION_ROOT);

            List<Class<?>> controllers = productionClasses.stream()
                    .filter(javaClass -> javaClass.isAnnotatedWith(RestController.class))
                    .sorted(Comparator.comparing(JavaClass::getName))
                    .map(JavaClass::reflect)
                    .toList();

            for (Class<?> controller : controllers) {
                registerControllerStub(registry, controller);
            }
        }

        private static <T> void registerControllerStub(BeanDefinitionRegistry registry, Class<T> controller) {
            String beanName = "openApiExportController:" + controller.getName();
            if (!registry.containsBeanDefinition(beanName)) {
                registry.registerBeanDefinition(
                        beanName,
                        BeanDefinitionBuilder.genericBeanDefinition(controller, () -> OBJENESIS.newInstance(controller))
                                .getBeanDefinition());
            }
        }
    }
}
