package com.vid2note.user;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.BailianAsrClient;
import com.vid2note.asr.CloudAsrClient;
import com.vid2note.asr.VolcanoAsrClient;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.crypto.SecretCrypto;
import com.vid2note.common.exception.BizException;
import com.vid2note.config.PortableCapabilities;
import com.vid2note.llm.LlmClient;
import com.vid2note.pipeline.TaskContext;
import com.vid2note.user.dto.ProviderModelReq;
import com.vid2note.user.dto.SaveProviderReq;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** ProviderService 归属/越权防护与用途校验单测（不连库）。 */
class ProviderServiceOwnershipTest {

    private static final LoginUser USER = new LoginUser(1L, "admin@vid2note.local", "ADMIN");
    private static boolean mybatisInit;

    private UserProviderMapper mapper;
    private UserProviderModelMapper modelMapper;
    private UserProviderRoleMapper roleMapper;
    private ProviderService service;

    private static synchronized void initMybatis() {
        if (mybatisInit) return;
        MybatisConfiguration cfg = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(cfg, "");
        TableInfoHelper.initTableInfo(assistant, UserProvider.class);
        TableInfoHelper.initTableInfo(assistant, UserProviderModel.class);
        TableInfoHelper.initTableInfo(assistant, UserProviderRole.class);
        mybatisInit = true;
    }

    @BeforeEach
    void setUp() {
        initMybatis();
        mapper = Mockito.mock(UserProviderMapper.class);
        modelMapper = Mockito.mock(UserProviderModelMapper.class);
        roleMapper = Mockito.mock(UserProviderRoleMapper.class);
        service = new ProviderService(mapper, modelMapper, roleMapper, Mockito.mock(SecretCrypto.class),
                Mockito.mock(LlmClient.class), Mockito.mock(CloudAsrClient.class),
                Mockito.mock(VolcanoAsrClient.class), Mockito.mock(BailianAsrClient.class),
                Mockito.mock(PortableCapabilities.class), new ObjectMapper());
    }

    private static UserProvider provider(long id, long userId, String preset) {
        UserProvider p = new UserProvider();
        p.setId(id);
        p.setUserId(userId);
        p.setPreset(preset);
        p.setName("p");
        return p;
    }

    private static UserProviderModel model(long id, long userId, long providerId, String kind) {
        UserProviderModel m = new UserProviderModel();
        m.setId(id);
        m.setUserId(userId);
        m.setProviderId(providerId);
        m.setKind(kind);
        m.setModel("m");
        return m;
    }

    @Test
    void asrEngineResolverUsesModelRowNameForProviderTest() {
        UserProvider custom = provider(50L, 1L, "custom");
        custom.setBaseUrl("https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1");
        custom.setModel("deepseek-v4.1-flash-1017");
        assertTrue("bailian".equals(AsrEngineResolver.engineOf(custom, "qwen-audio-3.0-asr-flash")));
        assertTrue("cloud".equals(AsrEngineResolver.engineOf(custom, "whisper-large-v3")));
    }

    @Test
    void cloudAsrRoutesQwenAudioOnAliyunCustomProviderToBailianNative() {
        UserProvider custom = provider(50L, 1L, "custom");
        custom.setBaseUrl("https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1");
        custom.setModel("qwen-audio-3.0-asr-flash");
        TaskContext.CloudAsr routed = service.cloudAsrOf(custom);
        assertTrue("bailian".equals(routed.engine()), "百炼兼容域名 + qwen-audio 应走原生协议");

        UserProvider whisper = provider(51L, 1L, "custom");
        whisper.setBaseUrl("https://api.groq.com/openai/v1");
        whisper.setModel("whisper-large-v3");
        assertTrue("cloud".equals(service.cloudAsrOf(whisper).engine()), "通用 whisper 仍走 OpenAI 兼容接口");

        UserProvider volcano = provider(52L, 1L, "volcano");
        volcano.setModel("doubao-asr");
        assertTrue("volcano".equals(service.cloudAsrOf(volcano).engine()), "火山卡走豆包协议");

        UserProvider arkPlan = provider(53L, 1L, "ark");
        arkPlan.setBaseUrl("https://ark.cn-beijing.volces.com/api/plan/v3");
        arkPlan.setModel("豆包语音识别");
        TaskContext.CloudAsr routedPlan = service.cloudAsrOf(arkPlan);
        assertTrue("volcano".equals(routedPlan.engine()), "存量火山方舟卡挂语音模型走豆包协议");
        assertTrue(VolcanoAsrClient.DEFAULT_ENDPOINT.equals(routedPlan.baseUrl()), "Agent Plan Base URL 自动走 Plan 端点");

        UserProvider arkNormal = provider(54L, 1L, "ark");
        arkNormal.setBaseUrl("https://ark.cn-beijing.volces.com/api/v3");
        arkNormal.setModel("豆包语音识别");
        TaskContext.CloudAsr routedNormal = service.cloudAsrOf(arkNormal);
        assertTrue("volcano".equals(routedNormal.engine()), "普通火山方舟 Base URL 挂语音模型走豆包协议");
        assertTrue(routedNormal.baseUrl().endsWith("/api/v3/sauc/bigmodel_nostream"), "普通方舟 Base URL 自动走标准语音端点");

        assertTrue("volcano".equals(VolcanoProviderSupport.publicPreset("ark")), "存量 ark 预设对外归一为 volcano");
        assertTrue("volcano".equals(VolcanoProviderSupport.publicPreset("volcano")), "volcano 预设保持不变");
    }

    @Test
    void updateProviderRejectsMissingAndForeignOwner() {
        when(mapper.selectById(10L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.updateProvider(USER, 10L, Mockito.mock(SaveProviderReq.class)));

        when(mapper.selectById(11L)).thenReturn(provider(11L, 2L, "custom"));
        BizException ex = assertThrows(BizException.class,
                () -> service.updateProvider(USER, 11L, Mockito.mock(SaveProviderReq.class)));
        assertTrue(ex.getMessage().contains("供应商不存在"));
        verify(mapper, never()).updateById(any(UserProvider.class));
    }

    @Test
    void deleteProviderRejectsForeignAndBuiltinLocal() {
        when(mapper.selectById(10L)).thenReturn(provider(10L, 2L, "custom"));
        assertThrows(BizException.class, () -> service.deleteProvider(USER, 10L));

        when(mapper.selectById(11L)).thenReturn(provider(11L, 1L, "local"));
        BizException local = assertThrows(BizException.class, () -> service.deleteProvider(USER, 11L));
        assertTrue(local.getMessage().contains("内置 FunASR 引擎不可删除"));
        verify(mapper, never()).deleteById(any(Long.class));
    }

    @Test
    void addModelRejectsForeignProvider() {
        when(mapper.selectById(10L)).thenReturn(provider(10L, 2L, "custom"));
        BizException ex = assertThrows(BizException.class,
                () -> service.addModel(USER, 10L, Mockito.mock(ProviderModelReq.class)));
        assertTrue(ex.getMessage().contains("供应商不存在"));
        verify(modelMapper, never()).insert(any(UserProviderModel.class));
    }

    @Test
    void setRoleRejectsInvalidRoleForeignModelAndKindMismatch() {
        BizException badRole = assertThrows(BizException.class, () -> service.setRole(USER, "bogus", null));
        assertTrue(badRole.getMessage().contains("无效的用途类型"));

        when(modelMapper.selectById(20L)).thenReturn(model(20L, 2L, 10L, "llm"));
        BizException foreign = assertThrows(BizException.class, () -> service.setRole(USER, "llm", 20L));
        assertTrue(foreign.getMessage().contains("模型不存在"));

        when(modelMapper.selectById(21L)).thenReturn(model(21L, 1L, 10L, "asr"));
        BizException kindLlm = assertThrows(BizException.class, () -> service.setRole(USER, "llm", 21L));
        assertTrue(kindLlm.getMessage().contains("不是大模型"));

        when(modelMapper.selectById(22L)).thenReturn(model(22L, 1L, 10L, "llm"));
        BizException kindAsr = assertThrows(BizException.class, () -> service.setRole(USER, "asr", 22L));
        assertTrue(kindAsr.getMessage().contains("不是语音模型"));
        verify(roleMapper, never()).insert(any(UserProviderRole.class));
        verify(roleMapper, never()).updateById(any(UserProviderRole.class));
    }

    @Test
    void updateModelRejectsForeignModel() {
        when(modelMapper.selectById(20L)).thenReturn(model(20L, 2L, 10L, "llm"));
        BizException ex = assertThrows(BizException.class,
                () -> service.updateModel(USER, 20L, Mockito.mock(ProviderModelReq.class)));
        assertTrue(ex.getMessage().contains("模型不存在"));
        verify(modelMapper, never()).updateById(any(UserProviderModel.class));
    }
}
