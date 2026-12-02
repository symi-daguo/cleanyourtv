#!/usr/bin/env python3
"""Render the Vuena CC0 cat into an 8-second "cat's day" loop for the video wallpaper.

This replaces the earlier Quaternius pass, which produced a white, untextured, motionless mesh - it looked like a
mannequin, and rightly got called out for it. Vuena's model is the same file class (CC0, rigged, animated) but it
carries a 2048 px painted albedo, blink and jaw bones, and 12 clips instead of one.

Assets: "Low Poly Cat" by Vuena, CC0 1.0 (see LICENSE-CC0-vuena.txt beside this script).
  https://github.com/Vuena/free-low-poly-animals-cc0   (GLB + FBX, cat / fox / owl)
  Same author's full pack of 36 animals: https://vuena.itch.io/blocky-pets-wildlife
Sketchfab copy is listed as CC BY 4.0; the GitHub files are the CC0 ones.

What it builds:
  - a small warm room: wood floor with a noise-driven grain, one wall, a rug, a potted plant, a ball
  - three-point light: warm key through an off-screen window, cool fill, cool rim to lift the cat off the wall
  - the four clips that read as "alive" rather than "a model turning": idle (blinks), sit, sleep, eat
  - 85 mm at f/2.0 so the room falls away and the cat stays sharp

Usage:

    Blender --background --python render-cat-life.py -- \
        --glb /path/animal_cat.glb --out /tmp/catlife

    ffmpeg -y -framerate 30 -i /tmp/catlife/idle/f_%04d.png \
        -framerate 30 -i /tmp/catlife/sit/f_%04d.png \
        -framerate 30 -i /tmp/catlife/sleep/f_%04d.png \
        -framerate 30 -i /tmp/catlife/eat/f_%04d.png \
        -filter_complex "[0:v][1:v][2:v][3:v]concat=n=4:v=1[o]" -map "[o]" \
        -c:v libx264 -profile:v main -level 4.0 -pix_fmt yuv420p -crf 21 -movflags +faststart \
        /tmp/catlife/cat-life.mp4

    bash skills/cleanyourtv-cn/scripts/push-videos.sh <tv ip> /tmp/catlife/cat-life.mp4

Notes that cost time to find:
  - the GLB imports an extra Icosphere and a second LOD; both are removed, or the camera frames the wrong thing
  - albedo/ORM are embedded in the GLB, so nothing needs wiring; a black cat means the texture failed to load,
    not that the lights are wrong
  - the clips are authored in place at 1 unit = 1 m with the cat about 0.4 m long, so light wattages are sane
  - clip lengths differ (idle 48, sit 48, sleep 72, eat 72 at 30 fps): concatenating them keeps each clip's own
    timing, which is what makes the transitions read as the cat changing its mind rather than as a cut
"""

import argparse
import math
import os
import random
import sys

import bpy
from mathutils import Vector


def args():
    argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    p = argparse.ArgumentParser()
    p.add_argument("--glb", required=True)
    p.add_argument("--out", required=True)
    p.add_argument("--pixel", type=int, default=1920)
    p.add_argument("--samples", type=int, default=64)
    p.add_argument("--clips", default="idle:48,sit:48,sleep:72,eat:72")
    return p.parse_args(argv)


def bbox(obj):
    pts = [obj.matrix_world @ Vector(c) for c in obj.bound_box]
    mn = Vector((min(p.x for p in pts), min(p.y for p in pts), min(p.z for p in pts)))
    mx = Vector((max(p.x for p in pts), max(p.y for p in pts), max(p.z for p in pts)))
    return mn, mx


def material(name, color, rough=0.8):
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    b = next(n for n in m.node_tree.nodes if n.type == "BSDF_PRINCIPLED")
    b.inputs["Base Color"].default_value = color
    b.inputs["Roughness"].default_value = rough
    return m


def main():
    a = args()
    bpy.ops.wm.read_factory_settings(use_empty=True)
    bpy.ops.import_scene.gltf(filepath=a.glb)
    scene = bpy.context.scene

    # The GLB brings a stray Icosphere and a second LOD level; either one in frame ruins the shot.
    for name in ("Icosphere", "cat_LOD1"):
        if name in bpy.data.objects:
            bpy.data.objects.remove(bpy.data.objects[name], do_unlink=True)
    mesh = bpy.data.objects["cat_LOD0"]
    arm = bpy.data.objects["cat"]

    mn, mx = bbox(mesh)
    size = mx - mn
    center = (mn + mx) / 2
    s_len = max(size.x, size.z)
    print(f"CAT {size.x:.2f} x {size.y:.2f} x {size.z:.2f}")

    # --- room ---
    bpy.ops.mesh.primitive_plane_add(size=14, location=(0, 0, mn.z - 0.001))
    floor = bpy.context.object
    fm = material("Floor", (0.36, 0.22, 0.14, 1), 0.62)
    nt = fm.node_tree
    noise = nt.nodes.new("ShaderNodeTexNoise")
    noise.inputs["Scale"].default_value = 9.0
    noise.inputs["Detail"].default_value = 6.0
    ramp = nt.nodes.new("ShaderNodeValToRGB")
    ramp.color_ramp.elements[0].color = (0.16, 0.09, 0.055, 1)
    ramp.color_ramp.elements[1].color = (0.40, 0.25, 0.16, 1)
    nt.links.new(noise.outputs["Fac"], ramp.inputs["Fac"])
    bsdf = next(n for n in nt.nodes if n.type == "BSDF_PRINCIPLED")
    nt.links.new(ramp.outputs["Color"], bsdf.inputs["Base Color"])
    floor.data.materials.append(fm)

    bpy.ops.mesh.primitive_plane_add(size=14, location=(0, 3.2, 2.0))
    wall = bpy.context.object
    wall.rotation_euler = (math.radians(90), 0, 0)
    wall.data.materials.append(material("Wall", (0.30, 0.28, 0.26, 1), 0.95))

    bpy.ops.mesh.primitive_cylinder_add(radius=0.85, depth=0.02, location=(0.1, 0.05, mn.z + 0.005))
    bpy.context.object.data.materials.append(material("Rug", (0.20, 0.10, 0.09, 1), 1.0))

    bpy.ops.mesh.primitive_cylinder_add(radius=0.22, depth=0.36, location=(1.05, 0.75, mn.z + 0.18))
    bpy.context.object.data.materials.append(material("Pot", (0.55, 0.30, 0.20, 1), 0.75))
    leaf = material("Leaf", (0.18, 0.42, 0.20, 1), 0.7)
    random.seed(7)
    for i in range(5):
        ang = i * 1.1
        bpy.ops.mesh.primitive_uv_sphere_add(
            radius=0.15,
            location=(1.05 + math.cos(ang) * 0.16, 0.75 + math.sin(ang) * 0.16, mn.z + 0.46 + i * 0.05))
        obj = bpy.context.object
        obj.scale = (1.0, 0.55, 0.30)
        obj.data.materials.append(leaf)

    bpy.ops.mesh.primitive_uv_sphere_add(radius=0.07, location=(-0.55, 0.42, mn.z + 0.07))
    bpy.context.object.data.materials.append(material("Ball", (0.85, 0.35, 0.30, 1), 0.35))

    world = bpy.data.worlds.new("Room")
    scene.world = world
    world.use_nodes = True
    world.node_tree.nodes["Background"].inputs[0].default_value = (0.05, 0.055, 0.07, 1)
    world.node_tree.nodes["Background"].inputs[1].default_value = 0.45

    # --- camera: the cat sits low in frame, upper right left free for tiles ---
    cam_data = bpy.data.cameras.new("Cam")
    cam = bpy.data.objects.new("Cam", cam_data)
    scene.collection.objects.link(cam)
    scene.camera = cam
    dist = s_len * 6.4
    cam.location = (center.x + dist * 0.30, center.y - dist * 0.92, center.z + s_len * 0.75)
    target = center + Vector((0, 0, s_len * 0.10))
    cam.rotation_euler = (target - cam.location).to_track_quat("-Z", "Y").to_euler()
    cam_data.lens = 60
    cam_data.dof.use_dof = True
    cam_data.dof.aperture_fstop = 2.0
    cam_data.dof.focus_distance = (target - cam.location).length

    def light(name, loc, energy, color, size_u):
        d = bpy.data.lights.new(name, type="AREA")
        d.energy = energy
        d.color = color
        d.size = size_u
        o = bpy.data.objects.new(name, d)
        scene.collection.objects.link(o)
        o.location = loc
        o.rotation_euler = (center - Vector(loc)).to_track_quat("-Z", "Y").to_euler()

    light("Key", (center.x + s_len * 3.0, center.y - s_len * 1.0, center.z + s_len * 2.6), 480, (1.0, 0.93, 0.80), s_len * 2.2)
    light("Fill", (center.x - s_len * 2.2, center.y - s_len * 1.6, center.z + s_len * 0.9), 85, (0.72, 0.82, 1.0), s_len * 2.0)
    light("Rim", (center.x - s_len * 0.4, center.y + s_len * 1.2, center.z + s_len * 1.2), 130, (0.85, 0.92, 1.0), s_len * 0.9)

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

    for spec in a.clips.split(","):
        name, _, count = spec.partition(":")
        act = bpy.data.actions.get(name)
        if act is None:
            print("MISSING CLIP", name)
            continue
        arm.animation_data.action = act
        out = os.path.join(a.out, name)
        os.makedirs(out, exist_ok=True)
        scene.frame_start = 0
        scene.frame_end = int(count) - 1
        scene.render.filepath = os.path.join(out, "f_")
        print("RENDER", name, count)
        bpy.ops.render.render(animation=True)
    print("ALL_DONE")


main()
