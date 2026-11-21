// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

// T1.386a: the glasses controller, its reconnect timer and its log moved to the main source set (`service/`); the
// Prototype screen and its tests keep their names through these aliases. The screen still names no Bluetooth or
// driver type (PrototypeSourceRulesTest A3 reads this directory and the controller's file).
internal typealias ProtoGlasses = app.hudcompanion.service.GlassesController
internal typealias ProtoGlassesLog = app.hudcompanion.service.GlassesLines
internal typealias ScopeTimer = app.hudcompanion.service.ScopeTimer
