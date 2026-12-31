// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import { isAgentAssetPluginType } from './pluginType'

/** 发布表单接受的文件形态：Skill 类（Skill / SwarmSkill）上传目录，其余 Agent 资产上传 zip 包。 */
export type PublishInputKind = 'skill_directory' | 'agent_zip'

export function publishInputKind(pluginType: string): PublishInputKind {
  return isAgentAssetPluginType(pluginType) ? 'agent_zip' : 'skill_directory'
}

/**
 * 切换发布类型后，已选文件是否继续沿用。
 * 已填写的元数据（名称、版本、简介、标签、图标）与类型无关，切换时始终保留；
 * 只有目录与 zip 之间切换时旧文件才无法用于新类型，需要清空重选。
 */
export function keepsPublishInputOnTypeSwitch(previousType: string, nextType: string): boolean {
  return publishInputKind(previousType) === publishInputKind(nextType)
}

/**
 * Agent 资产 zip 是否需要（重新）识别：有已选文件、处于 Agent 输入形态，
 * 且最近一次识别对应的发布类型与当前所选类型不一致（或尚未识别）。
 * 识别结果与当前类型对齐前提交保持禁用；对齐后自动解锁，避免切换/竞态把提交永久锁死。
 */
export function shouldInspectAgentZip(
  isAgentMode: boolean,
  hasFile: boolean,
  inspectedType: string | null,
  selectedType: string,
): boolean {
  return Boolean(isAgentMode && hasFile && inspectedType !== selectedType)
}
