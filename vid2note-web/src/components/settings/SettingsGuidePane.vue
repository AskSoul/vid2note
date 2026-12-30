<script setup lang="ts">
import { ref } from 'vue'

const guideOpen = ref<string[]>(['llm'])
</script>

<template>
        <div class="panel" style="line-height: 1.9">
          <h3 style="margin: 0 0 8px">{{ $t('settings.2e5fc413') }}</h3>
          <ul class="guide-list">
            <li>{{ $t('settings.752965dc') }}<b>{{ $t('settings.eb6f906f') }}</b> {{ $t('settings.c073bc41') }}<b>{{ $t('settings.a7e2f7e5') }}</b>{{ $t('settings.5336c929') }}</li>
            <li>{{ $t('settings.3bf5470c') }} <b>res-downloader</b> {{ $t('settings.56a53228') }}</li>
            <li>{{ $t('settings.df11e94b') }}<b>{{ $t('settings.e57123e1') }}</b>{{ $t('settings.2e449b1a') }}</li>
            <li>{{ $t('settings.fadd1760') }}</li>
            <li>{{ $t('settings.0bd83649') }}<b>{{ $t('settings.6d4e6120') }}</b>{{ $t('settings.9515717e') }}</li>
            <li>{{ $t('settings.e9dd874a') }}<b>{{ $t('settings.4928c494') }}</b>{{ $t('settings.1b4bf711') }}</li>
          </ul>
          <p class="muted" style="margin: 8px 0 0; font-size: 13px">
            {{ $t('settings.6f1cd9d3') }}
          </p>
        </div>

        <el-collapse v-model="guideOpen" class="guide-collapse">
          <el-collapse-item :title="$t('settings.d298cfc0')" name="login">
            <div class="guide-sec">
              <p>{{ $t('settings.138d71fc') }}<b>{{ $t('settings.1436a8ba') }}</b>{{ $t('settings.1a806769') }}</p>
              <p>{{ $t('settings.b98e124d') }}</p>
            </div>
          </el-collapse-item>

          <el-collapse-item :title="$t('settings.2321999d')" name="llm">
            <div class="guide-sec">
              <ol>
                <li>{{ $t('settings.2b1c5305') }}</li>
                <li>{{ $t('settings.0f9b8036') }}</li>
                <li>{{ $t('settings.b5286e2d') }} <b>API Key</b>{{ $t('settings.78cdc0b9') }}</li>
                <li>{{ $t('settings.366d166f') }}<b>{{ $t('settings.282d0dd9') }}</b>{{ $t('settings.26662887') }}</li>
                <li>{{ $t('settings.ee384c1e') }} <b>{{ $t('settings.dd9289d6') }}</b>{{ $t('settings.dd0652f2') }}<b>{{ $t('settings.fde1e58c') }}</b>{{ $t('settings.1f910907') }}<b>{{ $t('settings.9d28fec9') }}</b>{{ $t('settings.e4f549f4') }}</li>
              </ol>
              <a class="guide-shot" href="/guide/04-settings-llm.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/04-settings-llm.png" loading="lazy" :alt="$t('settings.8cba50a8')" />
              </a>
              <a class="guide-shot" href="/guide/05-provider-presets.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/05-provider-presets.png" loading="lazy" :alt="$t('settings.0407e264')" />
              </a>
              <a class="guide-shot" href="/guide/06-provider-form.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/06-provider-form.png" loading="lazy" :alt="$t('settings.c40970cd')" />
              </a>
            </div>
          </el-collapse-item>

          <el-collapse-item :title="$t('settings.38c46b5f')" name="asr">
            <div class="guide-sec">
              <ul>
                <li>{{ $t('settings.2ba1b8e0') }}<b>{{ $t('settings.1cd41b81') }}</b>{{ $t('settings.79d1db28') }}</li>
                <li>{{ $t('settings.6ca31a0e') }}</li>
                <li>{{ $t('settings.4fa76357') }}<b>{{ $t('settings.c276a1e5') }}</b>{{ $t('common.punct.period') }}</li>
                <li>{{ $t('settings.a6efa960') }}</li>
              </ul>
              <a class="guide-shot" href="/guide/07-settings-asr.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/07-settings-asr.png" loading="lazy" :alt="$t('settings.6531f8f7')" />
              </a>
            </div>
          </el-collapse-item>

          <el-collapse-item :title="$t('settings.221f28c6')" name="template">
            <div class="guide-sec">
              <ul>
                <li><b>{{ $t('settings.c5dca502') }}</b>{{ $t('settings.86abb213') }}</li>
                <li><b>{{ $t('settings.da64e5f2') }}</b>{{ $t('settings.2c310668') }}</li>
                <li>{{ $t('settings.d05b4c58') }}</li>
                <li><b>{{ $t('settings.de78823e') }}</b>{{ $t('settings.d8026d25') }}</li>
                <li><b>{{ $t('settings.7e8e044c') }}</b>{{ $t('settings.ae26e7e2') }} <code>{{ $t('settings.e5517862') }}</code> {{ $t('settings.99f705ab') }}</li>
              </ul>
              <a class="guide-shot" href="/guide/08-template-new.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/08-template-new.png" loading="lazy" :alt="$t('settings.85b4fa71')" />
              </a>
              <a class="guide-shot" href="/guide/09-template-list.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/09-template-list.png" loading="lazy" :alt="$t('settings.a9fd76e8')" />
              </a>
            </div>
          </el-collapse-item>

          <el-collapse-item :title="$t('settings.17400528')" name="cookie">
            <div class="guide-sec">
              <ul>
                <li><b>{{ $t('settings.493c8a9b') }}</b>{{ $t('settings.5868de7b') }}</li>
                <li><b>{{ $t('settings.0ac38405') }}</b>{{ $t('settings.6f31a2d4') }}</li>
                <li><b>YouTube</b>{{ $t('settings.fde1ea40') }}</li>
                <li>{{ $t('settings.10abc1b1') }}</li>
              </ul>
              <a class="guide-shot" href="/guide/10-settings-cookie.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/10-settings-cookie.png" loading="lazy" :alt="$t('settings.118edb76')" />
              </a>
            </div>
          </el-collapse-item>

          <el-collapse-item :title="$t('settings.e1a96eb7')" name="create">
            <div class="guide-sec">
              <ol>
                <li>{{ $t('settings.8b057497') }} <b>{{ $t('settings.cd4debdb') }}</b>{{ $t('settings.daf8befb') }}</li>
                <li>{{ $t('settings.6fc2c02f') }}</li>
                <li>{{ $t('settings.a770489b') }}<b>{{ $t('settings.1cf3375f') }}</b>{{ $t('settings.0ec86f8e') }}</li>
                <li>{{ $t('settings.275b9529') }} <b>{{ $t('settings.e57123e1') }}</b>{{ $t('settings.af097473') }}<b>{{ $t('settings.a109c22f') }}</b>{{ $t('settings.94c7f32e') }}<b>{{ $t('settings.3d0bcf45') }}</b>{{ $t('settings.1b731b4a') }}</li>
                <li>{{ $t('settings.20295b5e') }}<b>{{ $t('settings.368e0495') }}</b> {{ $t('settings.cfb0e8b5') }}<b>{{ $t('settings.788b470d') }}</b>{{ $t('settings.568a0e93') }}</li>
                <li>{{ $t('settings.5d042f9d') }}</li>
              </ol>
              <a class="guide-shot" href="/guide/11-create-task.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/11-create-task.png" loading="lazy" :alt="$t('settings.9b812f2f')" />
              </a>
              <a class="guide-shot" href="/guide/12-upload-dialog.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/12-upload-dialog.png" loading="lazy" :alt="$t('settings.70401f9d')" />
              </a>
              <a class="guide-shot" href="/guide/13-task-done.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/13-task-done.png" loading="lazy" :alt="$t('settings.6a94587b')" />
              </a>
            </div>
          </el-collapse-item>

          <el-collapse-item :title="$t('settings.7096b84d')" name="player">
            <div class="guide-sec">
              <ul>
                <li>{{ $t('settings.87aa0001') }} <b>{{ $t('settings.1c397c88') }}</b> {{ $t('settings.089bfcf0') }}</li>
                <li>{{ $t('settings.faea4433') }}<b>{{ $t('settings.89b1b4d3') }}</b>{{ $t('settings.d591e333') }}</li>
                <li><b>{{ $t('settings.621b4594') }}</b>{{ $t('settings.bdab2532') }}</li>
                <li><b>{{ $t('settings.bb870e79') }}</b>{{ $t('settings.8692b40a') }}<b>{{ $t('settings.3619c999') }}</b>{{ $t('settings.7ce78502') }}</li>
                <li><b>{{ $t('settings.7a36a9f5') }}</b>{{ $t('settings.b4796891') }}<b>{{ $t('settings.0cebf035') }}</b>{{ $t('settings.35a95c28') }}</li>
                <li>{{ $t('settings.7fe89f42') }}</li>
                <li>{{ $t('settings.fc5c80c0') }}</li>
              </ul>
              <a class="guide-shot" href="/guide/14-player-overview.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/14-player-overview.png" loading="lazy" :alt="$t('settings.dff21522')" />
              </a>
              <a class="guide-shot" href="/guide/27-bilingual-menu.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/27-bilingual-menu.png" loading="lazy" :alt="$t('settings.85a46888')" />
              </a>
              <a class="guide-shot" href="/guide/28-summary-ts.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/28-summary-ts.png" loading="lazy" :alt="$t('settings.db5e0ebb')" />
              </a>
              <a class="guide-shot" href="/guide/16-player-sync.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/16-player-sync.png" loading="lazy" :alt="$t('settings.8701a635')" />
              </a>
              <a class="guide-shot" href="/guide/15-player-mindmap.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/15-player-mindmap.png" loading="lazy" :alt="$t('settings.322811ce')" />
              </a>
              <a class="guide-shot" href="/guide/17-download-menu.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/17-download-menu.png" loading="lazy" :alt="$t('settings.1ea60bb8')" />
              </a>
            </div>
          </el-collapse-item>

          <el-collapse-item :title="$t('settings.ae5dbd13')" name="learn">
            <div class="guide-sec">
              <ul>
                <li>{{ $t('settings.881fba23') }}<b>{{ $t('settings.4928c494') }}</b>{{ $t('settings.30be55d3') }}</li>
                <li><b>{{ $t('settings.75fc5995') }}</b>{{ $t('settings.136474a6') }}</li>
                <li><b>{{ $t('settings.8de558fa') }}</b>{{ $t('settings.525baac6') }}</li>
                <li><b>{{ $t('settings.a4a47c8c') }}</b>{{ $t('settings.9a9633a0') }}</li>
                <li><b>{{ $t('settings.d068023d') }}</b>{{ $t('settings.4bea3ed0') }}</li>
                <li><b>{{ $t('settings.5070bb3b') }}</b>{{ $t('settings.2494f933') }}</li>
                <li><b>{{ $t('settings.1c20a01b') }}</b>{{ $t('settings.82624ddc') }}<b>{{ $t('settings.5a62958a') }}</b>{{ $t('settings.239bc99f') }} <b>{{ $t('settings.6f884234') }}</b>{{ $t('settings.acab4956') }}</li>
              </ul>
              <a class="guide-shot" href="/guide/21-ab-dialog.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/21-ab-dialog.png" loading="lazy" :alt="$t('settings.b5507e32')" />
              </a>
              <a class="guide-shot" href="/guide/22-word-popup.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/22-word-popup.png" loading="lazy" :alt="$t('settings.0d612cbc')" />
              </a>
              <a class="guide-shot" href="/guide/24-ai-explain.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/24-ai-explain.png" loading="lazy" :alt="$t('settings.ed55d0e8')" />
              </a>
              <a class="guide-shot" href="/guide/30-export-pdf.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/30-export-pdf.png" loading="lazy" :alt="$t('settings.015e7180')" />
              </a>
            </div>
          </el-collapse-item>

          <el-collapse-item :title="$t('settings.145a46dc')" name="org">
            <div class="guide-sec">
              <ul>
                <li><b>{{ $t('settings.4e566a5f') }}</b>{{ $t('settings.8bdb82d3') }}<b>{{ $t('settings.b193a9bf') }}</b>{{ $t('settings.5526f559') }}<b>{{ $t('settings.5314d0b5') }}</b>{{ $t('settings.d3be0fa8') }}<b>{{ $t('settings.bc45803d') }}</b>{{ $t('settings.9e1c98fa') }}<b>{{ $t('settings.e3dd8303') }}</b>{{ $t('settings.c0933d2e') }}<b>{{ $t('settings.eb27912e') }}</b>{{ $t('settings.d7017c1c') }}</li>
                <li>{{ $t('settings.80dc6ac0') }}<b>{{ $t('settings.37b422e8') }}</b>{{ $t('settings.0a21ff5d') }}<b>{{ $t('settings.1c62fd0f') }}</b>{{ $t('settings.c0e381aa') }}<b>{{ $t('settings.ac19f557') }}</b>{{ $t('settings.ed4b2d08') }}</li>
                <li><b>{{ $t('settings.2075670b') }}</b>{{ $t('settings.ce66ee84') }} <b>{{ $t('settings.ae0e7a84') }}</b> {{ $t('settings.53084edf') }} <b>{{ $t('settings.b886986a') }}</b> {{ $t('settings.27de44bf') }} <b>{{ $t('settings.ae0e7a84') }}</b> {{ $t('settings.51239cdc') }} <b>{{ $t('settings.b886986a') }}</b> {{ $t('settings.471b6ab3') }}<b>{{ $t('settings.ae0e7a84') }}</b> {{ $t('settings.ea496a16') }}</li>
                <li><b>{{ $t('settings.b886986a') }}</b>{{ $t('settings.b31d0c94') }} <b>{{ $t('settings.12e16e08') }}</b>{{ $t('settings.d33c69ea') }}<b>{{ $t('settings.ce843cb5') }}</b>{{ $t('settings.d36d3682') }}<b>{{ $t('settings.be69081b') }}</b>{{ $t('settings.1260e144') }}<b>{{ $t('settings.1c62fd0f') }}</b>{{ $t('settings.107f7f1a') }}<b>{{ $t('settings.ac19f557') }}</b>{{ $t('settings.72c4fc47') }}</li>
                <li>{{ $t('settings.63d36076') }}</li>
                <li>{{ $t('settings.68a11f50') }}</li>
                <li>{{ $t('settings.3e721274') }}</li>
              </ul>
              <a class="guide-shot" href="/guide/19-workbench-group.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/19-workbench-group.png" loading="lazy" :alt="$t('settings.1a05102b')" />
              </a>
              <a class="guide-shot" href="/guide/18-group-manage.png" target="_blank" rel="noopener" :title="$t('settings.9fadab2e')">
                <img src="/guide/18-group-manage.png" loading="lazy" :alt="$t('settings.400251bd')" />
              </a>
            </div>
          </el-collapse-item>

          <el-collapse-item :title="$t('settings.1e393c27')" name="faq">
            <div class="guide-sec">
              <table class="guide-keys">
                <tr><th>{{ $t('settings.4cc28a45') }}</th><th>{{ $t('settings.28c92671') }}</th><th>{{ $t('settings.ce374f87') }}</th></tr>
                <tr><td>{{ $t('settings.01ec5066') }}</td><td>{{ $t('settings.b0595114') }}</td><td>{{ $t('settings.e25adef3') }}</td></tr>
                <tr><td>← / →</td><td>{{ $t('settings.b0595114') }}</td><td>{{ $t('settings.69007650') }}</td></tr>
                <tr><td>F</td><td>{{ $t('settings.b0595114') }}</td><td>{{ $t('settings.c5caa012') }}</td></tr>
                <tr><td>A / D</td><td>{{ $t('settings.e71497a4') }}</td><td>{{ $t('settings.02c3bafe') }}</td></tr>
                <tr><td>Q</td><td>{{ $t('settings.e71497a4') }}</td><td>{{ $t('settings.bf30f49c') }}</td></tr>
                <tr><td>E</td><td>{{ $t('settings.e71497a4') }}</td><td>{{ $t('settings.45a466a1') }}</td></tr>
                <tr><td>S</td><td>{{ $t('settings.e71497a4') }}</td><td>{{ $t('settings.6630078c') }}</td></tr>
                <tr><td>Esc</td><td>{{ $t('settings.cf50c748') }}</td><td>{{ $t('settings.13f93eba') }}</td></tr>
                <tr><td>Enter</td><td>{{ $t('settings.1f62c435') }}</td><td>{{ $t('settings.6fc14792') }}</td></tr>
              </table>
              <ul>
                <li><b>{{ $t('settings.4ca5047c') }}</b>{{ $t('settings.3fc6708d') }}</li>
                <li><b>{{ $t('settings.f6133688') }}</b>{{ $t('settings.de51e604') }}</li>
                <li><b>{{ $t('settings.16351703') }}</b>{{ $t('settings.53adce34') }}</li>
                <li><b>{{ $t('settings.d74d4ca6') }}</b>{{ $t('settings.a817f019') }}</li>
                <li><b>{{ $t('settings.58421a49') }}</b>{{ $t('settings.3d80d200') }}</li>
                <li><b>{{ $t('settings.2d3b9638') }}</b>{{ $t('settings.289aef46') }}</li>
                <li><b>{{ $t('settings.3f18aa1f') }}</b>{{ $t('settings.6fbf304a') }}</li>
                <li><b>{{ $t('settings.170b3b56') }}</b>{{ $t('settings.66f801cd') }}</li>
              </ul>
            </div>
          </el-collapse-item>
        </el-collapse>
</template>

<style scoped>
.guide-collapse {
  margin-top: 14px;
  --el-collapse-header-height: 46px;
}
.guide-collapse :deep(.el-collapse-item__header) {
  font-weight: 600;
  font-size: 14.5px;
}
.guide-sec {
  line-height: 1.9;
  font-size: 13.5px;
  color: var(--el-text-color-regular);
}
.guide-sec ol,
.guide-sec ul {
  margin: 6px 0;
  padding-left: 20px;
}
.guide-sec li {
  margin: 4px 0;
}
.guide-sec code {
  background: var(--el-fill-color);
  border-radius: 4px;
  padding: 1px 6px;
  font-size: 12.5px;
}
.guide-shot {
  display: block;
  margin: 10px 0 14px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 10px;
  overflow: hidden;
  line-height: 0;
  transition: border-color 0.15s;
}
.guide-shot:hover {
  border-color: var(--el-color-primary);
}
.guide-shot img {
  display: block;
  width: 100%;
  height: auto;
}
.guide-keys {
  border-collapse: collapse;
  margin: 8px 0 12px;
  font-size: 13.5px;
}
.guide-keys th,
.guide-keys td {
  border: 1px solid var(--el-border-color-lighter);
  padding: 4px 14px;
  text-align: left;
}
.guide-keys th {
  background: var(--el-fill-color-light);
  font-weight: 600;
}

</style>
