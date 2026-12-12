package com.landfall.architecture;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.simpleNameEndingWith;
import static com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates.annotatedWith;
import static com.tngtech.archunit.lang.CompositeArchRule.of;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.GeneralCodingRules.NO_CLASSES_SHOULD_USE_FIELD_INJECTION;
import static com.tngtech.archunit.library.modules.syntax.ModuleRuleDefinition.modules;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.landfall.LandfallApplication;
import com.landfall.architecture.fixture.common.CommonViolator;
import com.landfall.architecture.fixture.module.alpha.AlphaConsumer;
import com.landfall.architecture.fixture.module.alpha.AlphaViolator;
import com.landfall.architecture.fixture.module.beta.BetaPublicApi;
import com.landfall.architecture.fixture.module.beta.internal.BetaSecret;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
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
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RestController;

class ModuleArchitectureTest {

    private static final String PRODUCTION_ROOT = "com.landfall";
    private static final String FIXTURE_ROOT = "com.landfall.architecture.fixture";

    /** 各模块独占表：表名只允许出现在归属模块的 SQL（或常量/注解）里。 */
    private static final Map<String, String> EXCLUSIVE_TABLE_OWNERS = Map.of(
            "sys_role", "auth",
            "sys_permission", "auth",
            "sys_user_role", "auth",
            "sys_role_permission", "auth",
            "sensitive_words", "moderation",
            "user_follows", "social",
            "media_assets", "media");

    private static final JavaClasses PRODUCTION_CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(PRODUCTION_ROOT);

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
    void moduleSources_keepExclusiveTableOwnershipInSql() throws IOException {
        Path moduleRoot = Path.of("src", "main", "java", "com", "landfall", "module");
        assertTrue(Files.isDirectory(moduleRoot), "应从 backend/ 工作目录扫描模块源码: " + moduleRoot.toAbsolutePath());
        Map<String, List<String>> offenders = new HashMap<>();
        try (Stream<Path> paths = Files.walk(moduleRoot)) {
            paths.filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().endsWith(".java"))
                    .forEach(file -> {
                        String moduleName =
                                moduleRoot.relativize(file).getName(0).toString();
                        for (Map.Entry<String, String> owner : EXCLUSIVE_TABLE_OWNERS.entrySet()) {
                            if (!moduleName.equals(owner.getValue()) && containsNonCommentTable(file, owner.getKey())) {
                                offenders
                                        .computeIfAbsent(owner.getKey(), ignored -> new ArrayList<>())
                                        .add(moduleRoot.relativize(file).toString());
                            }
                        }
                    });
        }
        assertTrue(offenders.isEmpty(), "跨模块 SQL 表所有权被侵犯: " + offenders);
    }

    private static boolean containsNonCommentTable(Path file, String table) {
        // 表名按词边界匹配（sys_role 不误伤 sys_role_permission），注释行排除以免误伤 javadoc 提及。
        String tableWordPattern = "\\b" + Pattern.quote(table) + "\\b";
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String trimmed = line.strip();
                if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) {
                    continue;
                }
                if (line.contains(table)
                        && Pattern.compile(tableWordPattern).matcher(line).find()) {
                    return true;
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return false;
    }
}
