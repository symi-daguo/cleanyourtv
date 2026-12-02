#!/usr/bin/env python3
"""Render a CC0 animal from the Quaternius pack into a 1080p wallpaper loop.

Why a renderer and not a runtime engine: this repo's launcher is a Java HOME app on Android 6-9 television
hardware. Filament would be 2-4 MB of library plus glTF and textures with GPU skinning, and the VIDAA's GL
driver already throws 0x500. Pre-rendering the animal once on a workstation and playing it back as a video costs
the set nothing but a decoder it already owns - the same path the video wallpaper uses for the ocean clips.

Usage (Blender is headless, so this runs unattended):

    /Applications/Blender.app/Contents/MacOS/Blender --background --python render-animal-theme.py -- \
        --pack "/path/to/Animal Pack Vol.2 by @Quaternius" --animal Cat --out /tmp/animal

  --animal   Cat, Dog, Wolf, Eagle or Piranha (the five meshes in the CC0 pack)
  --action   Idle (default) or Walking
  --frames   how many frames of the action to render (default: the whole 0-40 loop)
  --dist     camera distance in animal lengths (default 6.2: the subject fills about 45% of the frame,
             which leaves the upper right free for tiles)

Then make the loop and push it:

    ffmpeg -y -framerate 30 -i /tmp/animal/f_%04d.png \\
        -filter_complex "[0:v]split[a][b];[b]reverse[r];[a][r]concat=n=2:v=1[o]" -map "[o]" \\
        -c:v libx264 -profile:v main -level 4.0 -pix_fmt yuv420p -crf 20 -movflags +faststart \\
        /tmp/animal/loop.mp4
    bash skills/cleanyourtv-cn/scripts/push-videos.sh <tv ip> /tmp/animal/loop.mp4

The ping-pong (forward then reversed) doubles a 40-frame action to 80 frames, so a short idle cycle does not
read as a stutter.

Assets: Quaternius "Ultimate Animated Animal Pack", CC0 1.0, no attribution required.
https://quaternius.com/packs/ultimateanimatedanimals.html
"""

import argparse
import math
import os
import sys

import bpy
from mathutils import Vector


def parse_args():
    argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
    p = argparse.ArgumentParser()
    p.add_argument("--pack", required=True, help="folder holding Blends/ and FBX/")
    p.add_argument("--animal", default="Cat")
    p.add_argument("--action", default="Idle")
    p.add_argument("--frames", type=int, default=0, help="0 = the action's own range")
    p.add_argument("--dist", type=float, default=6.2, help="camera distance in animal lengths")
    p.add_argument("--out", required=True)
    p.add_argument("--pixel", type=int, default=1920)
    p.add_argument("--samples", type=int, default=64)
    return p.parse_args(argv)


def bbox(obj):
    pts = [obj.matrix_world @ Vector(c) for c in obj.bound_box]
    mn = Vector((min(p.x for p in pts), min(p.y for p in pts), min(p.z for p in pts)))
    mx = Vector((max(p.x for p in pts), max(p.y for p in pts), max(p.z for p in pts)))
    return mn, mx


def main():
    a = parse_args()
    blend = os.path.join(a.pack, "Blends", a.animal + ".blend")
    if not os.path.exists(blend):
        raise SystemExit("no such blend: " + blend)

    bpy.ops.wm.open_mainfile(filepath=blend)
    scene = bpy.context.scene
    mesh = bpy.data.objects[a.animal]
    arm = next(o for o in bpy.data.objects if o.type == "ARMATURE")

    # These meshes come in at ~5.7 units long. Working in metres - the scale a cat actually has - is what makes
    # light energy and depth of field behave; at 5.7 everything needs absurd wattages and the first attempt
    # renders a black silhouette.
    mn, mx = bbox(mesh)
    scale = 1.5 / max(mx.x - mn.x, mx.z - mn.z)
    arm.scale = (scale, scale, scale)
    bpy.context.view_layer.update()

    # Low-poly -> softly rounded: one subdivision and smooth shading. 800 faces becomes ~13k, which costs the
    # renderer nothing and is the difference between folded paper and a creature.
    sub = mesh.modifiers.new("Smooth", "SUBSURF")
    sub.levels = 2
    sub.render_levels = 2
    for poly in mesh.data.polygons:
        poly.use_smooth = True

    # Fur reads as matte with a hint of grain, not as plastic.
    for mat in bpy.data.materials:
        for node in mat.node_tree.nodes if mat.use_nodes else []:
            if node.type == "BSDF_PRINCIPLED":
                node.inputs["Roughness"].default_value = 0.88
                node.inputs["Metallic"].default_value = 0.0
            if node.type == "BSDF_DIFFUSE":
                node.inputs["Roughness"].default_value = 0.9

    mn, mx = bbox(mesh)
    size = mx - mn
    center = (mn + mx) / 2
    s = max(size.x, size.z)

    world = bpy.data.worlds.new("ThemeWorld")
    scene.world = world
    world.use_nodes = True
    bg = world.node_tree.nodes["Background"]
    bg.inputs[0].default_value = (0.12, 0.13, 0.16, 1.0)
    bg.inputs[1].default_value = 0.9

    cam_data = bpy.data.cameras.new("ThemeCam")
    cam = bpy.data.objects.new("ThemeCam", cam_data)
    scene.collection.objects.link(cam)
    scene.camera = cam
    dist = s * a.dist
    cam.location = (center.x + dist * 0.42, center.y - dist * 0.88, center.z + s * 0.55)
    target = center + Vector((0, 0, -size.z * 0.02))
    cam.rotation_euler = (target - cam.location).to_track_quat("-Z", "Y").to_euler()
    cam_data.lens = 85
    cam_data.dof.use_dof = True
    cam_data.dof.aperture_fstop = 1.8
    cam_data.dof.focus_distance = (target - cam.location).length

    def light(name, loc, energy, color, size_u):
        data = bpy.data.lights.new(name, type="AREA")
        data.energy = energy
        data.color = color
        data.size = size_u
        obj = bpy.data.objects.new(name, data)
        scene.collection.objects.link(obj)
        obj.location = loc
        obj.rotation_euler = (center - Vector(loc)).to_track_quat("-Z", "Y").to_euler()

    # Warm key, cool fill, cool rim: the rim is what separates the animal from the wall.
    light("Key", (center.x + s * 1.1, center.y - s * 1.3, center.z + s * 1.4), 300, (1.0, 0.94, 0.84), s * 0.9)
    light("Fill", (center.x - s * 1.7, center.y - s * 1.0, center.z + s * 0.6), 70, (0.68, 0.78, 1.0), s * 1.4)
    light("Rim", (center.x - s * 0.3, center.y + s * 1.6, center.z + s * 1.2), 180, (0.78, 0.88, 1.0), s * 0.8)

    bpy.ops.mesh.primitive_plane_add(size=s * 26, location=(center.x, center.y, mn.z - 0.001))
    floor_mat = bpy.data.materials.new("ThemeFloor")
    floor_mat.use_nodes = True
    fb = next(n for n in floor_mat.node_tree.nodes if n.type == "BSDF_PRINCIPLED")
    fb.inputs["Base Color"].default_value = (0.19, 0.20, 0.23, 1)
    fb.inputs["Roughness"].default_value = 0.7
    bpy.context.object.data.materials.append(floor_mat)

    bpy.ops.mesh.primitive_plane_add(size=s * 30, location=(center.x, center.y + s * 9, center.z))
    wall = bpy.context.object
    wall.rotation_euler = (math.radians(90), 0, 0)
    wall_mat = bpy.data.materials.new("ThemeWall")
    wall_mat.use_nodes = True
    wb = next(n for n in wall_mat.node_tree.nodes if n.type == "BSDF_PRINCIPLED")
    wb.inputs["Base Color"].default_value = (0.13, 0.14, 0.17, 1)
    wb.inputs["Roughness"].default_value = 0.95
    wall.data.materials.append(wall_mat)

    action = bpy.data.actions.get(a.action)
    if action and arm.animation_data:
        arm.animation_data.action = action
    start = int(action.frame_range[0]) if action else 0
    end = int(action.frame_range[1]) if action else 40
    if a.frames:
        end = start + a.frames - 1
    scene.frame_start = start
    scene.frame_end = end

    scene.render.engine = "BLENDER_EEVEE"
    scene.render.resolution_x = a.pixel
    scene.render.resolution_y = int(a.pixel * 9 / 16)
    # The packed .blend ships at 50%; without this the output is 960x540 whatever resolution_x says.
    scene.render.resolution_percentage = 100
    scene.render.image_settings.file_format = "PNG"
    scene.render.image_settings.color_mode = "RGB"
    try:
        scene.eevee.taa_render_samples = a.samples
    except Exception:
        pass

    os.makedirs(a.out, exist_ok=True)
    scene.render.filepath = os.path.join(a.out, "f_")
    print("RENDER", a.animal, action.name if action else "-", scene.frame_start, scene.frame_end,
          scene.render.resolution_x, scene.render.resolution_y, scene.render.resolution_percentage)
    bpy.ops.render.render(animation=True)
    print("SEQ_DONE")


main()
