package com.stratum;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import org.springframework.data.repository.Repository;
import org.springframework.web.bind.annotation.RestController;

/** Module boundary rules from docs/01-architecture.md, enforced on every build. */
@AnalyzeClasses(packages = "com.stratum", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule controllersDoNotTouchRepositories = noClasses()
            .that().areAnnotatedWith(RestController.class)
            .should().dependOnClassesThat().areAssignableTo(Repository.class)
            .because("controllers delegate to services; persistence stays behind the service layer");

    @ArchTest
    static final ArchRule transactionRepositoriesStayInModule = repositoriesOwnedBy("transaction");

    @ArchTest
    static final ArchRule simulatedServiceRepositoriesStayInModule = repositoriesOwnedBy("orchestration");

    @ArchTest
    static final ArchRule eventRepositoriesStayInModule = repositoriesOwnedBy("event");

    @ArchTest
    static final ArchRule auditRepositoriesStayInModule = repositoriesOwnedBy("audit");

    @ArchTest
    static final ArchRule authInternalsArePrivate = noClasses()
            .that().resideOutsideOfPackage("com.stratum.auth..")
            .and().resideOutsideOfPackage("com.stratum.common..")
            .should().dependOnClassesThat().resideInAnyPackage("com.stratum.auth.domain..", "com.stratum.auth.security..")
            .because("other modules see the caller only as auth.api.AuthenticatedUser");

    @ArchTest
    static final ArchRule commonDependsOnNoModule = noClasses()
            .that().resideInAPackage("com.stratum.common..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "com.stratum.auth..", "com.stratum.transaction..", "com.stratum.orchestration..",
                    "com.stratum.event..", "com.stratum.audit..");

    /** A module's tables are written only by that module: no other module may use its repositories. */
    private static ArchRule repositoriesOwnedBy(String module) {
        String pkg = "com.stratum." + module + "..";
        return noClasses()
                .that().resideOutsideOfPackage(pkg)
                .should().dependOnClassesThat(resideInAPackage(pkg).and(assignableTo(Repository.class)))
                .because("module " + module + " owns its tables and exposes services, not repositories");
    }
}
