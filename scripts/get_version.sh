case $1 in
    '-n')
        cat VERSION
        ;;
    '-c')
        # versionCode lives as a literal in app/build.gradle.kts; read it there
        # so VERSION and the changelog file name cannot drift apart.
        sed -n 's/.*versionCode *= *\([0-9][0-9]*\).*/\1/p' android-app/app/build.gradle.kts | head -1
        ;;
    *)
        echo 'error arg'
        exit 1
        ;;
esac