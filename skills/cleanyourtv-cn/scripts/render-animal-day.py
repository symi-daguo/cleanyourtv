#!/usr/bin/env python3
"""Render a CC0 animal through a full "day in the life" loop for the video wallpaper.

Assets: Vuena's "free-low-poly-animals-cc0" - cat, fox and owl as GLB + FBX, licence CC0 1.0 Universal
(public domain: no copyright reserved, commercial use allowed, attribution not required; the licence text ships
beside this script as LICENSE-CC0-vuena.txt).
    https://github.com/Vuena/free-low-poly-animals-cc0

Model facts this script relies on:
    ~9,600 triangles, 2048 px painted albedo + ORM embedded in the GLB, 19 bones
    12 clips at 30 fps, authored in place, 1 unit = 1 m, body ~0.4 m:
        sleep 72  idle 48  call 38  walk 19  eat 72  sit 48
        idle_alt 58  jump 32  attack 29  run 13  hit 14  death 32
    blink bones and a jaw bone, so the clips carry expression rather than only posture.

The day: sleep -> wake -> meow -> walk to the bowl -> eat -> sit -> groom -> walk -> hop up -> pounce -> run ->
settle. Twelve clips, ~16 s, which is long enough that a viewer does not perceive a loop. `attack` and `run` are
used as play, not aggression; `hit` and `death` are left out on purpose - a family set does not need them.

Usage:

    Blender --background --python render-animal-day.py -- \
        --glb animal_cat.glb --out /tmp/catday

    # concatenate (each clip keeps its authored length)
    ffmpeg -y -framerate 30 -i /tmp/catday/sleep/f_%04d.png -framerate 30 -i /tmp/catday/idle/f_%04d.png \
        ... -filter_complex "[0:v][1:v]...concat=n=12:v=1[o]" -map "[o]" \
        -c:v libx264 -profile:v main -level 4.0 -pix_fmt yuv420p -crf 21 -movflags +faststart out.mp4

Traps encoded here, each of which cost a render to find:
  * the GLB imports an extra Icosphere and a second LOD; either in frame ruins the shot
  * albedo/ORM are embedded, so a black cat means the texture did not load, not that the lights are wrong
  * the .blend carries resolution_percentage = 50, so 1920 silently came out 960x540
  * lighting a 5.7-unit mesh with small-model wattages renders a pure black silhouette; these clips are in
    metres, which is why the numbers below are sane
"""

import argparse
import math
import os
import random
import sys

import bpy
from mathutils import Vector

# clip: frames, in the order they play
DAY = [
    ("sleep", 72), ("idle", 48), ("call", 38), ("walk", 19), ("eat", 72), ("sit", 48),
    ("idle_alt", 58), ("walk", 19), ("jump", 32), ("attack", 29), ("run", 13), ("sit", 48),
]


def args():
    argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    p = argparse.ArgumentParser()
    p.add_argument("--glb", required=True)
    p.add_argument("--out", required=True)
    p.add_argument("--pixel", type=int, default=1920)
    p.add_argument("--samples", type=int, default=64)
    p.add_argument("--clips", default="", help="override, e.g. 'idle:48,sit:48'")
    return p.parse_args(argv)


def bbox(obj):
    pts = [obj.matrix_world @ Vector(c) for c in obj.bound_box]
    mn = Vector((min(p.x for p in pts), min(p.y for p in pts), min(p.z for p in pts)))
    mx = Vector((max(p.x for p in pts), max(p.y for p in pts), max(p.z for p in pts)))
    return mn, mx


def mat(name, color, rough=0.8):
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    b = next(n for n in m.node_tree.nodes if n.type == "BSDF_PRINCIPLED")
    b.inputs["Base Color"].default_value = color
    b.inputs["Roughness"].default_value = rough
    return m


def glow(name, color, strength):
    """A material that emits: window light, lamp bulb."""
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    nt = m.node_tree
    for n in list(nt.nodes):
        if n.type == "BSDF_PRINCIPLED":
            nt.nodes.remove(n)
    out = next(n for n in nt.nodes if n.type == "OUTPUT_MATERIAL")
    e = nt.nodes.new("ShaderNodeEmission")
    e.inputs[0].default_value = color
    e.inputs[1].default_value = strength
    nt.links.new(e.outputs[0], out.inputs["Surface"])
    return m


def build_room(mn, size):
    """A small warm room: floor, wall, window with light, curtains, a shelf of books, a bed, a lamp, a plant."""
    z0 = mn.z - 0.001

    bpy.ops.mesh.primitive_plane_add(size=16, location=(0, 0, z0))
    floor = bpy.context.object
    fm = mat("Floor", (0.34, 0.21, 0.13, 1), 0.62)
    nt = fm.node_tree
    noise = nt.nodes.new("ShaderNodeTexNoise")
    noise.inputs["Scale"].default_value = 11.0
    noise.inputs["Detail"].default_value = 6.0
    ramp = nt.nodes.new("ShaderNodeValToRGB")
    ramp.color_ramp.elements[0].color = (0.14, 0.08, 0.05, 1)
    ramp.color_ramp.elements[1].color = (0.40, 0.25, 0.16, 1)
    nt.links.new(noise.outputs["Fac"], ramp.inputs["Fac"])
    bsdf = next(n for n in nt.nodes if n.type == "BSDF_PRINCIPLED")
    nt.links.new(ramp.outputs["Color"], bsdf.inputs["Base Color"])
    floor.data.materials.append(fm)

    bpy.ops.mesh.primitive_plane_add(size=16, location=(0, 3.4, 2.2))
    wall = bpy.context.object
    wall.rotation_euler = (math.radians(90), 0, 0)
    wall.data.materials.append(mat("Wall", (0.32, 0.29, 0.26, 1), 0.95))

    # Window: a lit pane on the wall, a frame around it, two curtains. This is the single element that makes the
    # room read as "someone lives here" rather than a backdrop.
    bpy.ops.mesh.primitive_plane_add(size=1.0, location=(-1.9, 3.37, 1.35))
    pane = bpy.context.object
    pane.rotation_euler = (math.radians(90), 0, 0)
    pane.scale = (1.6, 1.15, 1)
    pane.data.materials.append(glow("Window", (1.0, 0.88, 0.72, 1), 2.2))

    frame_mat = mat("Frame", (0.72, 0.70, 0.66, 1), 0.7)
    for dx, dz, sx, sz in ((0, 0.60, 1.72, 0.05), (0, -0.60, 1.72, 0.05),
                           (-0.85, 0, 0.05, 1.22), (0.85, 0, 0.05, 1.22), (0, 0, 0.035, 1.2)):
        bpy.ops.mesh.primitive_cube_add(size=1, location=(-1.9 + dx, 3.34, 1.35 + dz))
        bar = bpy.context.object
        bar.scale = (sx, 0.06, sz)
        bar.data.materials.append(frame_mat)

    curtain_mat = mat("Curtain", (0.55, 0.26, 0.24, 1), 1.0)
    for cx in (-2.85, -0.95):
        bpy.ops.mesh.primitive_cube_add(size=1, location=(cx, 3.25, 1.45))
        cur = bpy.context.object
        cur.scale = (0.22, 0.10, 1.55)
        cur.rotation_euler = (0, 0, math.radians(2))
        cur.data.materials.append(curtain_mat)

    # Shelf with books, to the right of the window. The books stand ON the board: same z base, same x span,
    # otherwise they float (first attempt had them hanging 40 cm above it).
    shelf_z = 0.98
    shelf_x0, shelf_x1 = 0.45, 1.75
    bpy.ops.mesh.primitive_cube_add(size=1, location=((shelf_x0 + shelf_x1) / 2, 3.28, shelf_z))
    shelf = bpy.context.object
    shelf.scale = ((shelf_x1 - shelf_x0) / 2, 0.15, 0.03)
    shelf.data.materials.append(mat("Shelf", (0.30, 0.20, 0.14, 1), 0.75))
    book_cols = [(0.62, 0.22, 0.20), (0.24, 0.38, 0.52), (0.74, 0.62, 0.30),
                 (0.35, 0.45, 0.32), (0.52, 0.30, 0.48), (0.70, 0.46, 0.26)]
    random.seed(11)
    x = shelf_x0 + 0.10
    for i, col in enumerate(book_cols):
        h = 0.17 + random.random() * 0.07
        bpy.ops.mesh.primitive_cube_add(size=1, location=(x, 3.28, shelf_z + 0.03 + h / 2))
        bk = bpy.context.object
        bk.scale = (0.038, 0.12, h)
        bk.data.materials.append(mat("Book%d" % i, (*col, 1), 0.85))
        x += 0.10

    # Floor lamp: a pole and a warm globe.
    bpy.ops.mesh.primitive_cylinder_add(radius=0.03, depth=1.5, location=(-1.30, 1.15, z0 + 0.75))
    bpy.context.object.data.materials.append(mat("Pole", (0.25, 0.25, 0.27, 1), 0.4))
    bpy.ops.mesh.primitive_uv_sphere_add(radius=0.17, location=(-1.30, 1.15, z0 + 1.55))
    bpy.context.object.data.materials.append(glow("Bulb", (1.0, 0.82, 0.55, 1), 6.0))

    # Plant and a ball.
    bpy.ops.mesh.primitive_cylinder_add(radius=0.20, depth=0.34, location=(-1.55, 0.75, z0 + 0.17))
    bpy.context.object.data.materials.append(mat("Pot", (0.52, 0.30, 0.20, 1), 0.75))
    leaf = mat("Leaf", (0.16, 0.36, 0.18, 1), 0.7)
    for i in range(6):
        ang = i * 1.05
        bpy.ops.mesh.primitive_uv_sphere_add(
            radius=0.14,
            location=(-1.55 + math.cos(ang) * 0.15, 0.75 + math.sin(ang) * 0.15, z0 + 0.42 + i * 0.05))
        obj = bpy.context.object
        obj.scale = (1.0, 0.62, 0.42)
        obj.data.materials.append(leaf)

    bpy.ops.mesh.primitive_uv_sphere_add(radius=0.06, location=(-0.45, 0.38, z0 + 0.06))
    bpy.context.object.data.materials.append(mat("Ball", (0.82, 0.32, 0.28, 1), 0.35))


def main():
    a = args()
    bpy.ops.wm.read_factory_settings(use_empty=True)
    bpy.ops.import_scene.gltf(filepath=a.glb)
    scene = bpy.context.scene

    for name in ("Icosphere", "cat_LOD1"):
        if name in bpy.data.objects:
            bpy.data.objects.remove(bpy.data.objects[name], do_unlink=True)
    mesh = bpy.data.objects["cat_LOD0"]
    arm = bpy.data.objects["cat"]

    mn, mx = bbox(mesh)
    size = mx - mn
    center = (mn + mx) / 2
    s_len = max(size.x, size.z)
    print(f"ANIMAL {size.x:.2f} x {size.y:.2f} x {size.z:.2f}")

    build_room(mn, size)

    world = bpy.data.worlds.new("Room")
    scene.world = world
    world.use_nodes = True
    world.node_tree.nodes["Background"].inputs[0].default_value = (0.05, 0.055, 0.07, 1)
    world.node_tree.nodes["Background"].inputs[1].default_value = 0.40

    cam_data = bpy.data.cameras.new("Cam")
    cam = bpy.data.objects.new("Cam", cam_data)
    scene.collection.objects.link(cam)
    scene.camera = cam
    dist = s_len * 6.6
    cam.location = (center.x + dist * 0.26, center.y - dist * 0.94, center.z + s_len * 0.72)
    target = center + Vector((0, 0, s_len * 0.12))
    cam.rotation_euler = (target - cam.location).to_track_quat("-Z", "Y").to_euler()
    cam_data.lens = 55
    cam_data.dof.use_dof = True
    cam_data.dof.aperture_fstop = 2.0
    cam_data.dof.focus_distance = (target - cam.location).length

    def light(name, loc, energy, color, su):
        d = bpy.data.lights.new(name, type="AREA")
        d.energy = energy
        d.color = color
        d.size = su
        o = bpy.data.objects.new(name, d)
        scene.collection.objects.link(o)
        o.location = loc
        o.rotation_euler = (center - Vector(loc)).to_track_quat("-Z", "Y").to_euler()

    # Warm window key from the left, cool fill from camera side, warm lamp bounce from the right.
    light("Key", (-2.4, 2.0, 2.4), 380, (1.0, 0.90, 0.74), 2.4)
    light("Fill", (1.6, -2.2, 1.6), 90, (0.74, 0.83, 1.0), 2.6)
    light("Rim", (0.6, 2.6, 2.0), 140, (1.0, 0.86, 0.66), 1.6)

    scene.render.engine = "BLENDER_EEVEE"
    scene.render.resolution_x = a.pixel
    scene.render.resolution_y = int(a.pixel * 9 / 16)
    scene.render.resolution_percentage = 100
    scene.render.image_settings.file_format = "PNG"
    scene.render.image_settings.color_mode = "RGB"
    try:
        scene.eevee.taa_render_samples = a.samples
    except Exception:
        pass

    if arm.animation_data is None:
        arm.animation_data_create()

    plan = DAY
    if a.clips:
        plan = []
        for spec in a.clips.split(","):
            n, _, c = spec.partition(":")
            plan.append((n, int(c)))

    for name, frames in plan:
        act = bpy.data.actions.get(name)
        if act is None:
            print("MISSING CLIP", name)
            continue
        arm.animation_data.action = act
        out = os.path.join(a.out, name)
        os.makedirs(out, exist_ok=True)
        scene.frame_start = 0
        scene.frame_end = frames - 1
        scene.render.filepath = os.path.join(out, "f_")
        print("RENDER", name, frames)
        bpy.ops.render.render(animation=True)
    print("ALL_DONE")


main()
