# Vahti (Paper 26.3+)
## GitHub
1. Pura zip. Tee osoitteessa github.com: New repository -> nimi Vahti -> Create.
2. "uploading an existing file" -> raahaa src, build.gradle.kts, settings.gradle.kts, README.md -> Commit.
3. Add file -> Create new file -> nimeksi .github/workflows/build.yml -> liitä zipin samannimisen tiedoston sisältö -> Commit.
4. Actions-välilehti -> odota vihreää merkkiä -> Artifacts -> Vahti (sisällä .jar).
## Palvelin
1. Jar plugins-kansioon, käynnistä kerran.
2. Muokkaa plugins/Vahti/config.yml (server-name, owners, admins), käynnistä uudelleen.
## Komennot (owner ja admin)
/vanish, /disguise self, /disguise off, /warn, /warns, /sban, /freeze, /invsee, /sc, /vahtiloki
Vain owner: /apply <nimi>

## Cheat-tunnistukset
X-ray ja warn-commands antavat varoituksen (3 = 30 pv ban).
Fly, speed, jesus, reach, killaura, autoclicker, nuker, fastplace ja scaffold vain ilmoittavat.
config.yml: checks.give-warnings: true -> nekin antavat varoituksen.
