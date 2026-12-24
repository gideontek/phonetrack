# R8 shrinks and optimizes the release build. No keep rules are needed: the app uses no reflection, and
# the manifest components and AndroidX bring their own.

# Keep the real class and method names: hiding them gains nothing in an open source app and saves only
# 5% of the APK. Line numbers in a release stack trace still need the build's mapping.txt (retrace).
-dontobfuscate
