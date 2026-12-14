package com.cma;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/** 架构 3.2、10.2 的依赖规则 */
@AnalyzeClasses(packages = "com.cma", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule domainIsPure = noClasses().that().resideInAPackage("..domain..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "..infra..", "..app..");

    @ArchTest
    static final ArchRule noCloudPluginInBusiness = noClasses().that().resideOutsideOfPackages("com.cma.cloud..", "com.cma")
            .should().dependOnClassesThat().resideInAnyPackage("com.cma.cloud.aliyun..", "com.cma.cloud.huawei..",
                    "com.cma.cloud.tencent..", "com.cma.cloud.ctyun..");
}
