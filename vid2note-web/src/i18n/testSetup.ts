import catalogs from './catalog'
import { installCatalogs } from './index'

// vi.resetModules() 后 i18n 模块会重新初始化：把目录挂在 globalThis，让 index 模块自行同步安装
;(globalThis as unknown as { __v2nCatalogs?: typeof catalogs }).__v2nCatalogs = catalogs
installCatalogs(catalogs)