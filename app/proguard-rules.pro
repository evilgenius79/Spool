# The page talks to the app through androidx.webkit's WebMessageListener, which ships its
# own consumer rules.

# Named in the manifest and created by the Google Cast SDK by reflection.
-keep class io.github.evilgenius79.spool.CastOptionsProvider { <init>(); }
