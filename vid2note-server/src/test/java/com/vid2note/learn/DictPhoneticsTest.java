package com.vid2note.learn;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 音标工具：ARPAbet→IPA 重音归位 与 ICIBA 记法归一化 */
class DictPhoneticsTest {

    // ---------- arpabetToIpa：重音符标到音节首 ----------

    @Test
    void 单音节词重音在词首() {
        assertEquals("ˈnu", DictLibraryService.arpabetToIpa(List.of("N", "UW1")));
        assertEquals("ˈstrɔŋ", DictLibraryService.arpabetToIpa(List.of("S", "T", "R", "AO1", "NG")));
    }

    @Test
    void water重音在w前() {
        assertEquals("ˈwɔtɚ", DictLibraryService.arpabetToIpa(List.of("W", "AO1", "T", "ER0")));
    }

    @Test
    void computer音节界切在pj丛() {
        assertEquals("kəmˈpjutɚ",
                DictLibraryService.arpabetToIpa(List.of("K", "AH0", "M", "P", "Y", "UW1", "T", "ER0")));
    }

    @Test
    void information次重音与主重音归位() {
        assertEquals("ˌɪnfɚˈmeɪʃən",
                DictLibraryService.arpabetToIpa(List.of("IH2", "N", "F", "ER0", "M", "EY1", "SH", "AH0", "N")));
    }

    @Test
    void 不可切分丛重音落在末辅音前() {
        // gz 不是合法音节首：exist → ɪɡˈzɪst（重音符在 g 后 z 前）
        assertEquals("ɪɡˈzɪst", DictLibraryService.arpabetToIpa(List.of("IH0", "G", "Z", "IH1", "S", "T")));
    }

    @Test
    void 弱读AH与ER转中央元音() {
        assertEquals("əˈbaʊt", DictLibraryService.arpabetToIpa(List.of("AH0", "B", "AW1", "T")));
    }

    // ---------- normalizePhonetic：ICIBA 记法归一 ----------

    @Test
    void 多读音只留第一个并归一() {
        assertEquals("ɡəˈrɑːʒ", DictLibraryService.normalizePhonetic("gә'rɑ:ʒ. 'gærɑ:ʒ", true));
        // ICIBA 记法的 ASCII 元音（ai/i 等）保持原样，只归一 schwa/重音/长度符
        assertEquals("ədˈvaiziː", DictLibraryService.normalizePhonetic("әd'vaizi:. .ædvai'zi:", true));
        assertEquals("ˈælɒi", DictLibraryService.normalizePhonetic("'ælɒi; ә'lɒi", true));
    }

    @Test
    void 截断尾巴剥离() {
        assertEquals("ˈɑːftəˌmɑːkit", DictLibraryService.normalizePhonetic("'ɑ:ftә.mɑ:kit. 'æf-", true));
    }

    @Test
    void 次重音点转ˌ() {
        assertEquals("ˌintəˈnæʃənəl", DictLibraryService.normalizePhonetic(".intә'næʃәnәl", true));
        assertEquals("ˈɑːftəˌmɑːkit", DictLibraryService.normalizePhonetic("'ɑ:ftә.mɑ:kit", true));
    }

    @Test
    void 逗号次重音与音节界尖号() {
        // ICIBA 的 , 次重音（含长度符后）→ ˌ；^ 为音节界标记，剥离；", " 与 ",," 为变体分隔
        assertEquals("əˌbeiliəˈneiʃən", DictLibraryService.normalizePhonetic("ә,beiliә'neiʃәn", true));
        assertEquals("ˌæbmaiˈreiʃən", DictLibraryService.normalizePhonetic(",æbmai'^reiʃәn", true));
        assertEquals("əˌbærɔˈnəusis", DictLibraryService.normalizePhonetic("ә,bærɔ^'nәusis", true));
        assertEquals("ˈɔːlbɔː", DictLibraryService.normalizePhonetic("'ɔ:lbɔ:^", true));
        assertEquals("ɑːˌtʃɑːkɑːˈtjərə", DictLibraryService.normalizePhonetic("ɑ:,tʃɑ:kɑ:'tjәrә", true));
        assertEquals("ˈeibrəhæm", DictLibraryService.normalizePhonetic("'eibrәhæm, -hәm", true));
        assertEquals("ˌæsidəjˈfilik", DictLibraryService.normalizePhonetic(",æsidәj'filik,,æsi'dɔfilik", true));
    }

    @Test
    void ASCII冒号与撇号转标准IPA() {
        assertEquals("njuː", DictLibraryService.normalizePhonetic("nju:", true));
        assertEquals("həˈləu", DictLibraryService.normalizePhonetic("hә'lәu", true));
        assertEquals("θɒːt", DictLibraryService.normalizePhonetic("θɒ:t", true));
    }

    @Test
    void 英式字段美式r化转回() {
        assertEquals("ˈænsəˈfon", DictLibraryService.normalizePhonetic("'ænsɚ'fon", true));
        assertEquals("əˌfɔdɚˈbɪlətɪ".replace("ɚ", "ə"),
                DictLibraryService.normalizePhonetic("əˌfɔdɚ'bɪlətɪ", true));
    }

    @Test
    void 美式字段保留r化() {
        assertEquals("wˈɔtɚ", DictLibraryService.normalizePhonetic("wˈɔtɚ", false));
        assertEquals("ˈpɑːdkæst", DictLibraryService.normalizePhonetic("ˈpɑːdkæst", false));
    }

    @Test
    void 白名单拒绝脏输出() {
        assertFalse(DictLibraryService.isValidIpa("ˈhəˈlo 中文"));
        assertFalse(DictLibraryService.isValidIpa(""));
        assertTrue(DictLibraryService.isValidIpa("ˈwɔtɚ"));
        assertTrue(DictLibraryService.isValidIpa("ˌɪnfɚˈmeɪʃən"));
    }

    @Test
    void 清洗不过白名单时原样返回() {
        String weird = "həˈləu#";
        assertEquals(weird, DictLibraryService.normalizePhonetic(weird, true));
    }
}
