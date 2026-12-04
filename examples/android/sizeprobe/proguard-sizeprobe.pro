# Keep rules for both size-probe flavors (P-15): none.
#
# This file is shared by `bare` and `pizco` and deliberately holds no rule at all, and in
# particular no Pizco keep rule. R8 therefore keeps what the probe's code reaches, what the
# manifest names (AAPT2's rules), what proguard-android-optimize.txt keeps, and what each
# dependency's own consumer rules keep; examples/size.sh lists those consumer rules for each delta.
