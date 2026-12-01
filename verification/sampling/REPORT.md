# Direct source sampling 1.5.1

User reports nearby vehicles look blurrier after correction than in raw fisheye.
Inspection confirms the optional AI path projects to 240–480px wide before
neural enlargement; the other corrected path also used temporal mixing, unlike
the raw OES comparison. These can remove or alter fine texture. This does not
establish that they explain every instance of reported blur.

Default `preserveDetail` mode now uses the OES decoder texture directly for
screen-resolution inverse projection and Catmull-Rom reconstruction (bilinear
when HD sampling is disabled). No frame cache, temporal blending, neural resizing,
screen sharpening or contrast pass runs in this mode. Existing lens calibration
and framing remain user-controlled. The mode is persisted and can be disabled
to compare the older enhancement path.

`tools/compare_sampling.py` uses the same source frame, Panini parameters, output
size and crop to isolate the effect of first projecting to 360×288 then resizing
to 1440×1152 versus direct full-size projection. The resulting comparison shows
loss of wheel/window/ground texture from the smaller intermediate. It is a CPU
sampling diagnostic, not a phone screenshot, full AI comparison or quality score.

Signed 1.5.1/code 13 installed successfully on phone 2410DPN6CC. Release build,
lint and v2 signature passed. A phone screenshot showed corrected video rendering.
The full physical-device regression script was attempted twice, but UIAutomator
could not obtain idle state and no hierarchy was produced. Five-view switching
and raw pixel equality assertions were therefore NOT executed. Do not claim them
passed. No emulator used. No calibrated resolution/MTF measurement is claimed.

Further diagnosis should compare a nearby vehicle at matched apparent size in
raw and corrected modes, because inverse projection itself can magnify the source
nonuniformly. No original-video ground-truth resolution is inferred from sharpening.
