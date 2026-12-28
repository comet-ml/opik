/^\+\+\+ /{f=substr($0,7); next} /^--- /{next}
/^@@/{split($3,a,/[,+]/); n=a[2]; next}
/^\+/{if (f ~ /^apps\/opik-frontend\/src\// && f !~ /\/src\/ui\// && f !~ /\.(test|stories)\./) print f":"n": "substr($0,2); n++; next}
/^ /{n++}
