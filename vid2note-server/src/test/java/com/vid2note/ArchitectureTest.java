package com.vid2note;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/** 架构边界护栏：防止历史拆分后的依赖方向回退（循环依赖、Controller/Mapper 反向依赖等）。 */
@AnalyzeClasses(packages = "com.vid2note", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    private static final DescribedPredicate<JavaClass> REPOSITORY_MAPPERS =
            new DescribedPredicate<>("repository mappers under com.vid2note") {
                @Override
                public boolean test(JavaClass c) {
                    return c.getPackageName().startsWith("com.vid2note") && c.getSimpleName().endsWith("Mapper");
                }
            };

    private static final DescribedPredicate<JavaClass> SERVICES =
            new DescribedPredicate<>("services under com.vid2note") {
                @Override
                public boolean test(JavaClass c) {
                    return c.getPackageName().startsWith("com.vid2note") && c.getSimpleName().endsWith("Service");
                }
            };

    @ArchTest
    static final ArchRule services_do_not_depend_on_controllers =
            noClasses().that().haveSimpleNameEndingWith("Service")
                    .should().dependOnClassesThat().haveSimpleNameEndingWith("Controller");

    @ArchTest
    static final ArchRule task_service_does_not_depend_on_task_group_service =
            noClasses().that().haveSimpleName("TaskService")
                    .should().dependOnClassesThat().haveSimpleName("TaskGroupService");

    @ArchTest
    static final ArchRule mappers_do_not_depend_on_services =
            noClasses().that().haveSimpleNameEndingWith("Mapper")
                    .should().dependOnClassesThat().haveSimpleNameEndingWith("Service");

    @ArchTest
    static final ArchRule ai_package_does_not_depend_on_legacy_admin_package =
            noClasses().that().resideInAPackage("com.vid2note.ai..")
                    .should().dependOnClassesThat().resideInAPackage("com.vid2note.admin..");

    // ===== 2026-12-25 M1.1：AI 助手工具执行器拆分后的边界护栏 =====

    @ArchTest
    static final ArchRule ai_chat_service_does_not_depend_on_repository_mappers =
            noClasses().that().haveSimpleName("AiChatService")
                    .should().dependOnClassesThat(REPOSITORY_MAPPERS);

    @ArchTest
    static final ArchRule ai_chat_read_tools_do_not_depend_on_write_tools_or_confirm =
            noClasses().that().haveSimpleName("AiChatReadTools")
                    .should().dependOnClassesThat().haveSimpleName("AiChatWriteTools")
                    .orShould().dependOnClassesThat().haveSimpleName("AiChatConfirmService");

    @ArchTest
    static final ArchRule ai_chat_write_tools_do_not_depend_on_read_tools =
            noClasses().that().haveSimpleName("AiChatWriteTools")
                    .should().dependOnClassesThat().haveSimpleName("AiChatReadTools");

    @ArchTest
    static final ArchRule ai_chat_confirm_service_does_not_depend_on_tools =
            noClasses().that().haveSimpleName("AiChatConfirmService")
                    .should().dependOnClassesThat().haveSimpleName("AiChatReadTools")
                    .orShould().dependOnClassesThat().haveSimpleName("AiChatWriteTools");

    @ArchTest
    static final ArchRule ai_chat_tool_classes_do_not_depend_on_controllers =
            noClasses().that().haveSimpleNameEndingWith("Tools")
                    .or().haveSimpleName("AiChatConfirmService")
                    .or().haveSimpleName("AiChatToolSupport")
                    .should().dependOnClassesThat().haveSimpleNameEndingWith("Controller");

    @ArchTest
    static final ArchRule ai_chat_tool_support_does_not_depend_on_services_or_mappers =
            noClasses().that().haveSimpleName("AiChatToolSupport")
                    .should().dependOnClassesThat(SERVICES)
                    .orShould().dependOnClassesThat(REPOSITORY_MAPPERS);
}
