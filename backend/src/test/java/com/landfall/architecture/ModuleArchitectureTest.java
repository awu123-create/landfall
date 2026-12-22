package com.landfall.architecture;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.simpleNameEndingWith;
import static com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates.annotatedWith;
import static com.tngtech.archunit.lang.CompositeArchRule.of;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.GeneralCodingRules.NO_CLASSES_SHOULD_USE_FIELD_INJECTION;
import static com.tngtech.archunit.library.modules.syntax.ModuleRuleDefinition.modules;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.landfall.LandfallApplication;
import com.landfall.architecture.fixture.common.CommonViolator;
import com.landfall.architecture.fixture.module.alpha.AlphaConsumer;
import com.landfall.architecture.fixture.module.alpha.AlphaViolator;
import com.landfall.architecture.fixture.module.beta.BetaPublicApi;
import com.landfall.architecture.fixture.module.beta.internal.BetaSecret;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RestController;

class ModuleArchitectureTest {

    private static final String PRODUCTION_ROOT = "com.landfall";
    private static final String FIXTURE_ROOT = "com.landfall.architecture.fixture";

    /** 各模块独占表：SQL 语句中的表名只允许出现在归属模块（迁移建表清单与它自动对账）。 */
    private static final Map<String, String> EXCLUSIVE_TABLE_OWNERS = Map.ofEntries(
            Map.entry("sys_user", "auth"),
            Map.entry("sys_role", "auth"),
            Map.entry("sys_permission", "auth"),
            Map.entry("sys_user_role", "auth"),
            Map.entry("sys_role_permission", "auth"),
            Map.entry("user_activity_logs", "common"),
            Map.entry("user_follows", "social"),
            Map.entry("posts", "post"),
            Map.entry("tags", "post"),
            Map.entry("post_tags", "post"),
            Map.entry("media_assets", "media"),
            Map.entry("media_upload_sessions", "media"),
            Map.entry("sensitive_words", "moderation"),
            Map.entry("post_likes", "interaction"),
            Map.entry("post_collects", "interaction"),
            Map.entry("post_ratings", "interaction"),
            Map.entry("comments", "interaction"),
            Map.entry("comment_likes", "interaction"),
            Map.entry("comment_reports", "interaction"));

    /** 扫描根：module/<m> 归属 <m>，common 归属 common，storage 归属 storage，其余不归属不检查。 */
    private static final Path PRODUCTION_SOURCE_ROOT = Path.of("src", "main", "java", "com", "landfall");

    private static final Path TEST_SOURCE_ROOT = Path.of("src", "test", "java");

    private static final Pattern FORBIDDEN_IT_CONTEXT_OVERRIDE = Pattern.compile(
            "@(?:[A-Za-z0-9_$.]+\\.)?(?:TestPropertySource|DynamicPropertySource|SpringBootTest|MockBean|MockitoBean|SpyBean|MockitoSpyBean|DirtiesContext|TestConfiguration|Import|ActiveProfiles|ContextConfiguration)\\b");

    private static final Pattern RAW_SQL_INSERT = Pattern.compile("(?i)INSERT\\s+INTO");

    private static final JavaClasses PRODUCTION_CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(PRODUCTION_ROOT);

    private static final DescribedPredicate<JavaClass> MODULE_INTERNAL_PACKAGE_ROOT =
            new DescribedPredicate<>("reside directly in a com.landfall.module.<m>.internal package root") {
                @Override
                public boolean test(JavaClass javaClass) {
                    String packageName = javaClass.getPackageName();
                    return packageName.startsWith("com.landfall.module.") && packageName.endsWith(".internal");
                }
            };

    private static final DescribedPredicate<JavaClass> MODULE_INTERNAL_SUBPACKAGE =
            new DescribedPredicate<>("reside in a com.landfall.module.<m>.internal.<subpackage>") {
                @Override
                public boolean test(JavaClass javaClass) {
                    return javaClass.getPackageName().contains(".internal.");
                }
            };

    private static final ArchCondition<JavaClass> NOT_DEPEND_ON_OWN_MODULE_INTERNAL_SUBPACKAGE =
            new ArchCondition<>("not depend on internal subpackages of its own module") {
                @Override
                public void check(JavaClass source, ConditionEvents events) {
                    String ownInternalSubpackagePrefix = source.getPackageName() + ".";
                    for (Dependency dependency : source.getDirectDependenciesFromSelf()) {
                        JavaClass target = dependency.getTargetClass();
                        if (MODULE_INTERNAL_SUBPACKAGE.test(target)
                                && target.getPackageName().startsWith(ownInternalSubpackagePrefix)) {
                            events.add(SimpleConditionEvent.violated(
                                    dependency,
                                    source.getName() + " depends on internal subpackage class " + target.getName()));
                        }
                    }
                }
            };

    @Test
    void productionClasses_areScannedNonEmpty() {
        assertFalse(PRODUCTION_CLASSES.isEmpty());
        assertTrue(PRODUCTION_CLASSES.contain(LandfallApplication.class));
    }

    @Test
    void productionModules_doNotAccessOtherModulesInternalPackages() {
        noExternalAccessToModuleInternal(PRODUCTION_ROOT).check(PRODUCTION_CLASSES);
    }

    @Test
    void moduleInternalPackageRoots_doNotDependOnOwnModuleInternalSubpackages() {
        ArchRuleDefinition.classes()
                .that(MODULE_INTERNAL_PACKAGE_ROOT)
                .should(NOT_DEPEND_ON_OWN_MODULE_INTERNAL_SUBPACKAGE)
                .check(PRODUCTION_CLASSES);
    }

    @Test
    void productionModules_areFreeOfCycles() {
        modules()
                .definedByPackages(PRODUCTION_ROOT + ".module.(*)..")
                .should()
                .beFreeOfCycles()
                .allowEmptyShould(true)
                .check(PRODUCTION_CLASSES);
        modules()
                .definedByPackages(PRODUCTION_ROOT + ".common.(*)..")
                .should()
                .beFreeOfCycles()
                .check(PRODUCTION_CLASSES);
        // internal 子包切片不放 allowEmptyShould：包名漂移或切片被清空时必须报错，而不是静默放行。
        modules()
                .definedByPackages(PRODUCTION_ROOT + ".module.auth.internal.(*)..")
                .should()
                .beFreeOfCycles()
                .check(PRODUCTION_CLASSES);
        modules()
                .definedByPackages(PRODUCTION_ROOT + ".module.media.internal.(*)..")
                .should()
                .beFreeOfCycles()
                .check(PRODUCTION_CLASSES);
        modules()
                .definedByPackages(PRODUCTION_ROOT + ".module.interaction.internal.(*)..")
                .should()
                .beFreeOfCycles()
                .check(PRODUCTION_CLASSES);
        modules()
                .definedByPackages(PRODUCTION_ROOT + ".module.post.internal.(*)..")
                .should()
                .beFreeOfCycles()
                .check(PRODUCTION_CLASSES);
    }

    @Test
    void persistenceTypes_areNotPublic() {
        ArchRuleDefinition.classes()
                .that()
                .resideInAPackage(PRODUCTION_ROOT + "..")
                .and(simpleNameEndingWith("Entity")
                        .or(simpleNameEndingWith("Mapper"))
                        .or(annotatedWith("com.baomidou.mybatisplus.annotation.TableName")))
                .should()
                .notBePublic()
                .check(PRODUCTION_CLASSES);
    }

    @Test
    void controllers_doNotDependOnMappersOrEntities() {
        noClasses()
                .that()
                .areAnnotatedWith(RestController.class)
                .or()
                .areAnnotatedWith(Controller.class)
                .should()
                .dependOnClassesThat(resideInAPackage(PRODUCTION_ROOT + "..")
                        .and(simpleNameEndingWith("Mapper")
                                .or(simpleNameEndingWith("Entity"))
                                .or(annotatedWith("com.baomidou.mybatisplus.annotation.TableName"))))
                .allowEmptyShould(true)
                .check(PRODUCTION_CLASSES);
    }

    @Test
    void productionClasses_doNotUseFieldInjection() {
        NO_CLASSES_SHOULD_USE_FIELD_INJECTION.allowEmptyShould(true).check(PRODUCTION_CLASSES);
    }

    @Test
    void commonClasses_doNotDependOnModules() {
        ArchRuleDefinition.noClasses()
                .that()
                .resideInAPackage(PRODUCTION_ROOT + ".common..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage(PRODUCTION_ROOT + ".module..")
                .allowEmptyShould(true)
                .check(PRODUCTION_CLASSES);
    }

    @Test
    void moduleInternalRule_allowsPublicApiAndSameModuleInternalAccess() {
        JavaClasses allowedFixtures =
                new ClassFileImporter().importClasses(AlphaConsumer.class, BetaPublicApi.class, BetaSecret.class);

        noExternalAccessToModuleInternal(FIXTURE_ROOT).check(allowedFixtures);
    }

    @Test
    void moduleInternalRule_blocksCrossModuleInternalAccess() {
        JavaClasses crossModuleViolation = new ClassFileImporter().importClasses(AlphaViolator.class, BetaSecret.class);

        AssertionError error = assertThrows(AssertionError.class, () -> noExternalAccessToModuleInternal(FIXTURE_ROOT)
                .check(crossModuleViolation));

        assertTrue(error.getMessage().contains("AlphaViolator"), error.getMessage());
        assertTrue(error.getMessage().contains("BetaSecret"), error.getMessage());
    }

    @Test
    void moduleInternalRule_blocksCommonToModuleInternalAccess() {
        JavaClasses commonViolation = new ClassFileImporter().importClasses(CommonViolator.class, BetaSecret.class);

        AssertionError error = assertThrows(AssertionError.class, () -> noExternalAccessToModuleInternal(FIXTURE_ROOT)
                .check(commonViolation));

        assertTrue(error.getMessage().contains("CommonViolator"), error.getMessage());
        assertTrue(error.getMessage().contains("BetaSecret"), error.getMessage());
    }

    @Test
    void commonDoesNotDependOnModulesRule_blocksViolatingFixture() {
        JavaClasses violation = new ClassFileImporter().importClasses(CommonViolator.class, BetaSecret.class);

        AssertionError error = assertThrows(AssertionError.class, () -> ArchRuleDefinition.noClasses()
                .that()
                .resideInAPackage(FIXTURE_ROOT + ".common..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage(FIXTURE_ROOT + ".module..")
                .check(violation));

        assertTrue(error.getMessage().contains("CommonViolator"), error.getMessage());
    }

    private static ArchRule noExternalAccessToModuleInternal(String rootPackage) {
        String modulePackages = rootPackage + ".module..";
        ArchRule crossModuleRule = modules()
                .definedByPackages(rootPackage + ".module.(*)..")
                .should()
                .onlyDependOnEachOtherThroughClassesThat()
                .resideOutsideOfPackage("..internal..")
                .allowEmptyShould(true);
        ArchRule nonModuleRule = noClasses()
                .that()
                .resideOutsideOfPackage(modulePackages)
                .should()
                .dependOnClassesThat(resideInAPackage(modulePackages).and(resideInAPackage("..internal..")))
                .allowEmptyShould(true);
        return of(crossModuleRule).and(nonModuleRule);
    }

    @Test
    void storagePackage_staysPureObjectStoragePortWithoutWebOrLocalFilesystemTypes() {
        // 对象存储端口是全仓底座：不得反向依赖业务模块，也不得沾染 Web / Servlet / 本地文件系统类型
        noClasses()
                .that()
                .resideInAPackage(PRODUCTION_ROOT + ".storage..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage(PRODUCTION_ROOT + ".module..")
                .check(PRODUCTION_CLASSES);
        noClasses()
                .that()
                .resideInAPackage(PRODUCTION_ROOT + ".storage..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("org.springframework.web..", "jakarta.servlet..", "java.nio.file..")
                .orShould()
                .dependOnClassesThat()
                .haveFullyQualifiedName("java.io.File")
                .check(PRODUCTION_CLASSES);
    }

    @Test
    void workerPackage_isPureJavaWithoutSpringDatabaseRedisOrAwsSdk() {
        noClasses()
                .that()
                .resideInAPackage(PRODUCTION_ROOT + ".worker..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework..",
                        "jakarta..",
                        "java.sql..",
                        "javax.sql..",
                        "com.baomidou..",
                        "org.apache.ibatis..",
                        "org.flywaydb..",
                        "org.postgresql..",
                        "io.lettuce..",
                        "cn.dev33..",
                        "software.amazon.awssdk..",
                        PRODUCTION_ROOT + ".common..",
                        PRODUCTION_ROOT + ".storage..")
                .allowEmptyShould(false)
                .check(PRODUCTION_CLASSES);
        noClasses()
                .that()
                .resideInAnyPackage(
                        PRODUCTION_ROOT + ".common..", PRODUCTION_ROOT + ".storage..", PRODUCTION_ROOT + ".module..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage(PRODUCTION_ROOT + ".worker..")
                .allowEmptyShould(true)
                .check(PRODUCTION_CLASSES);
    }

    @Test
    void moduleSources_keepExclusiveTableOwnershipInSql() throws IOException {
        assertTrue(
                Files.isDirectory(PRODUCTION_SOURCE_ROOT),
                "应从 backend/ 工作目录扫描源码: " + PRODUCTION_SOURCE_ROOT.toAbsolutePath());
        Map<String, List<String>> offenders = findTableOwnershipOffenders(PRODUCTION_SOURCE_ROOT);
        assertTrue(offenders.isEmpty(), "跨模块 SQL 表所有权被侵犯: " + offenders);
    }

    /** 迁移表名自动集合对账：新增第 17 张表忘记登记归属直接报错，登记了但迁移不存在同样报错。 */
    @Test
    void migrationTables_areExactlyTheExclusiveTableOwners() throws IOException {
        Path migrationRoot = Path.of("src", "main", "resources", "db", "migration");
        assertTrue(Files.isDirectory(migrationRoot), "应从 backend/ 工作目录扫描 Flyway 迁移: " + migrationRoot.toAbsolutePath());
        Pattern createTablePattern =
                Pattern.compile("(?i)CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?([a-zA-Z_][a-zA-Z0-9_]*)");
        TreeSet<String> createdTables = new TreeSet<>();
        try (Stream<Path> paths = Files.walk(migrationRoot)) {
            for (Path file : paths.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().matches("V\\d+__.*\\.sql"))
                    .toList()) {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    java.util.regex.Matcher matcher = createTablePattern.matcher(line);
                    if (matcher.find()) {
                        createdTables.add(matcher.group(1).toLowerCase());
                    }
                }
            }
        }
        TreeSet<String> registeredOwners = new TreeSet<>(EXCLUSIVE_TABLE_OWNERS.keySet());
        assertEquals(registeredOwners, createdTables, "Flyway 建表清单与 EXCLUSIVE_TABLE_OWNERS 不一致");
    }

    @Test
    void tableOwnershipScan_flagsCrossModuleSql(@TempDir Path tempRoot) throws IOException {
        Path offender = tempRoot.resolve(Path.of("module", "gamma", "internal", "CrossModuleSql.java"));
        Files.createDirectories(offender.getParent());
        Files.writeString(
                offender,
                """
                package com.landfall.module.gamma.internal;
                import com.baomidou.mybatisplus.annotation.TableName;
                @TableName("tags")
                class CrossModuleSql {
                    String sql = \"""
                        SELECT id
                          FROM
                            posts
                         WHERE id = ?
                        \""";
                    String other = "UPDATE comments SET status = 'NORMAL'";
                }
                """,
                StandardCharsets.UTF_8);

        Map<String, List<String>> offenders = findTableOwnershipOffenders(tempRoot);
        assertTrue(offenders.containsKey("tags"), "跨模块 @TableName 应被拦截: " + offenders);
        assertTrue(offenders.containsKey("posts"), "跨行 SQL SELECT ... FROM\\n posts 应被拦截: " + offenders);
        assertTrue(offenders.containsKey("comments"), "跨模块 UPDATE comments 应被拦截: " + offenders);
        assertEquals(1, offenders.get("tags").size());
        assertEquals(1, offenders.get("posts").size());
        assertEquals(1, offenders.get("comments").size());
    }

    @Test
    void integrationTests_keepSingleSpringContextWithoutOverridesOrMockBeans() throws IOException {
        assertTrue(Files.isDirectory(TEST_SOURCE_ROOT), "应从 backend/ 工作目录扫描测试源码: " + TEST_SOURCE_ROOT.toAbsolutePath());
        List<String> offenders = findIntegrationAnnotationOffenders(TEST_SOURCE_ROOT);
        assertTrue(offenders.isEmpty(), "*IT 严禁使用单上下文破坏性注解: " + offenders);
    }

    @Test
    void testSources_containNoRawSqlInserts() throws IOException {
        assertTrue(Files.isDirectory(TEST_SOURCE_ROOT), "应从 backend/ 工作目录扫描测试源码: " + TEST_SOURCE_ROOT.toAbsolutePath());
        List<String> offenders = findRawSqlInsertOffenders(TEST_SOURCE_ROOT);
        assertTrue(offenders.isEmpty(), "测试源码严禁裸 SQL 插库，请走真实接口或夹具: " + offenders);
    }

    @Test
    void integrationAnnotationScan_flagsOverridesOnlyInItSources(@TempDir Path tempRoot) throws IOException {
        Path allowed = tempRoot.resolve("OpenApiContractExportTest.java");
        Files.writeString(
                allowed,
                "class OpenApiContractExportTest { @TestPropertySource void ok() {} }",
                StandardCharsets.UTF_8);
        Path commentOnly = tempRoot.resolve("CommentedIT.java");
        Files.writeString(
                commentOnly, "class CommentedIT {\n// @MockBean\n/* @DirtiesContext */\n}", StandardCharsets.UTF_8);
        Path offender = tempRoot.resolve("OffendingIT.java");
        Files.writeString(
                offender,
                "@MockBean class OffendingIT { @MockitoBean void x() {} @DirtiesContext class Inner {} }",
                StandardCharsets.UTF_8);
        Path secondOffender = tempRoot.resolve("CustomBootIT.java");
        Files.writeString(
                secondOffender,
                "@SpringBootTest(properties = \"a=1\") class CustomBootIT { @DynamicPropertySource static void p() {} @MockitoSpyBean Object spy; }",
                StandardCharsets.UTF_8);

        Path fullyQualifiedOffender = tempRoot.resolve("FullyQualifiedIT.java");
        Files.writeString(
                fullyQualifiedOffender,
                "@org.springframework.test.context.TestPropertySource class FullyQualifiedIT {}",
                StandardCharsets.UTF_8);

        List<String> offenders = findIntegrationAnnotationOffenders(tempRoot);

        assertEquals(
                List.of("CustomBootIT.java", "FullyQualifiedIT.java", "OffendingIT.java"),
                offenders.stream().sorted().toList());
    }

    @Test
    void rawSqlInsertScan_flagsNonCommentInsertsCaseInsensitively(@TempDir Path tempRoot) throws IOException {
        String forbiddenSql = "insert " + "into posts (id) VALUES (1)";
        Path offender = tempRoot.resolve(Path.of("module", "BadSqlTest.java"));
        Files.createDirectories(offender.getParent());
        Files.writeString(
                offender, "class BadSqlTest { String sql = \"" + forbiddenSql + "\"; }", StandardCharsets.UTF_8);
        Path commentOnly = tempRoot.resolve("CommentOnlyTest.java");
        Files.writeString(
                commentOnly,
                "class CommentOnlyTest {\n// " + forbiddenSql + "\n/* " + forbiddenSql + " */\n}",
                StandardCharsets.UTF_8);

        List<String> offenders = findRawSqlInsertOffenders(tempRoot);

        assertEquals(List.of(Path.of("module", "BadSqlTest.java").toString()), offenders);
    }

    private static List<String> findIntegrationAnnotationOffenders(Path scanRoot) {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(scanRoot)) {
            paths.filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().endsWith("IT.java"))
                    .forEach(file -> {
                        try {
                            String source = stripJavaComments(Files.readString(file, StandardCharsets.UTF_8));
                            if (FORBIDDEN_IT_CONTEXT_OVERRIDE.matcher(source).find()) {
                                offenders.add(scanRoot.relativize(file).toString());
                            }
                        } catch (IOException ex) {
                            throw new UncheckedIOException(ex);
                        }
                    });
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return offenders;
    }

    private static List<String> findRawSqlInsertOffenders(Path scanRoot) {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(scanRoot)) {
            paths.filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().endsWith(".java"))
                    .forEach(file -> {
                        try {
                            String source = stripJavaComments(Files.readString(file, StandardCharsets.UTF_8));
                            if (RAW_SQL_INSERT.matcher(source).find()) {
                                offenders.add(scanRoot.relativize(file).toString());
                            }
                        } catch (IOException ex) {
                            throw new UncheckedIOException(ex);
                        }
                    });
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return offenders;
    }

    @Test
    void tableOwnershipScan_ignoresCommentsSimilarNamesAndNonSqlLines(@TempDir Path tempRoot) throws IOException {
        Path innocent = tempRoot.resolve(Path.of("module", "gamma", "internal", "Innocent.java"));
        Files.createDirectories(innocent.getParent());
        Files.writeString(
                innocent,
                """
                package com.landfall.module.gamma.internal;
                import io.swagger.v3.oas.annotations.tags.Tag;
                // 阳哥的笔记：我们从不直接读 user_follows 表，统一走 MutualFollowDirectory。
                /** javadoc 提及 posts 与 comments 也只是注释，不是 SQL。 */
                class Innocent {
                    @Tag(name = "posts")
                    @org.springframework.web.bind.annotation.RequestMapping("/api/v1/posts")
                    String notSql = "posts";
                }
                """,
                StandardCharsets.UTF_8);

        // 前缀相似表名：auth 模块内 SQL 同时提及 sys_role 与 sys_role_permission，
        // sys_role 的词边界不误伤 sys_role_permission，归属方自身引用一律放行。
        Path authOwned = tempRoot.resolve(Path.of("module", "auth", "internal", "AuthOwnedSql.java"));
        Files.createDirectories(authOwned.getParent());
        Files.writeString(
                authOwned,
                """
                package com.landfall.module.auth.internal;
                class AuthOwnedSql {
                    String sql = "SELECT id FROM sys_role_permission";
                }
                """,
                StandardCharsets.UTF_8);

        Map<String, List<String>> offenders = findTableOwnershipOffenders(tempRoot);
        assertTrue(offenders.isEmpty(), "不应误报注释、非 SQL 行、归属方自身引用与前缀相似表名: " + offenders);
    }

    private static Map<String, List<String>> findTableOwnershipOffenders(Path scanRoot) {
        Map<String, List<String>> offenders = new HashMap<>();
        try (Stream<Path> paths = Files.walk(scanRoot)) {
            paths.filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().endsWith(".java"))
                    .forEach(file -> {
                        String owner = ownerOf(scanRoot, file);
                        if (owner == null) {
                            return;
                        }
                        String relative = scanRoot.relativize(file).toString();
                        for (Map.Entry<String, String> entry : EXCLUSIVE_TABLE_OWNERS.entrySet()) {
                            if (!owner.equals(entry.getValue()) && containsNonCommentSqlTable(file, entry.getKey())) {
                                offenders
                                        .computeIfAbsent(entry.getKey(), ignored -> new ArrayList<>())
                                        .add(relative);
                            }
                        }
                    });
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return offenders;
    }

    private static String ownerOf(Path scanRoot, Path file) {
        Path relative = scanRoot.relativize(file);
        String first = relative.getName(0).toString();
        if ("module".equals(first) && relative.getNameCount() >= 2) {
            return relative.getName(1).toString();
        }
        if ("common".equals(first) || "storage".equals(first) || "worker".equals(first)) {
            return first;
        }
        return null;
    }

    private static boolean containsNonCommentSqlTable(Path file, String table) {
        // 剥离单行与多行注释后：
        // 1) 拦截 @TableName("<table>") 跨模块实体绑定；
        // 2) 提取全部单行字符串与多行文本块字面量，只要同一字面量内含 SQL 关键字即按词边界扫描表名（覆盖跨行 FROM\n posts）。
        Pattern tableWord = Pattern.compile("\\b" + Pattern.quote(table) + "\\b");
        Pattern tableNameAnnotation = Pattern.compile("@TableName\\s*\\([^)]*\"\\s*" + Pattern.quote(table) + "\\s*\"");
        Pattern sqlKeyword = Pattern.compile(
                "(?is)\\b(SELECT|INSERT|UPDATE|DELETE|FROM|JOIN|WHERE|VALUES|RETURNING|CONFLICT|EXISTS)\\b");
        Pattern stringLiteral = Pattern.compile("\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\r\\n])*\"");
        try {
            String source = stripJavaComments(Files.readString(file, StandardCharsets.UTF_8));
            if (!source.contains(table)) {
                return false;
            }
            if (tableNameAnnotation.matcher(source).find()) {
                return true;
            }
            java.util.regex.Matcher matcher = stringLiteral.matcher(source);
            while (matcher.find()) {
                String literal = matcher.group();
                if (literal.contains(table)
                        && sqlKeyword.matcher(literal).find()
                        && tableWord.matcher(literal).find()) {
                    return true;
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return false;
    }

    private static String stripJavaComments(String source) {
        // 状态机剥离 // 与 /* ... */，保留字符串与文本块字面量内部字符不被误切（如 URL 中的 http://）。
        StringBuilder out = new StringBuilder(source.length());
        int len = source.length();
        int i = 0;
        while (i < len) {
            if (source.startsWith("\"\"\"", i)) {
                int end = source.indexOf("\"\"\"", i + 3);
                if (end < 0) {
                    out.append(source, i, len);
                    break;
                }
                out.append(source, i, end + 3);
                i = end + 3;
            } else if (source.charAt(i) == '"') {
                out.append('"');
                i++;
                while (i < len) {
                    char ch = source.charAt(i);
                    out.append(ch);
                    i++;
                    if (ch == '\\' && i < len) {
                        out.append(source.charAt(i));
                        i++;
                    } else if (ch == '"') {
                        break;
                    }
                }
            } else if (source.startsWith("//", i)) {
                int nl = source.indexOf('\n', i + 2);
                if (nl < 0) {
                    break;
                }
                out.append('\n');
                i = nl + 1;
            } else if (source.startsWith("/*", i)) {
                int end = source.indexOf("*/", i + 2);
                if (end < 0) {
                    break;
                }
                out.append(' ');
                i = end + 2;
            } else {
                out.append(source.charAt(i));
                i++;
            }
        }
        return out.toString();
    }
}
