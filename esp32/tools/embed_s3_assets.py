Import("env")  # noqa: F821

asset_object = env.File(env.subst("$BUILD_DIR/s3_assets.bin.o"))
env.AppendUnique(PIOBUILDFILES=[asset_object])
env.Depends("$PIOMAINPROG", asset_object)
