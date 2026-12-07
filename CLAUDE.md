# Conventions

## Copyright / author header

This project is SuperGrid Institute's, proprietary. New source files (Java, XML, Python, etc.) must use this header:

```
Copyright (c) <year>, SuperGrid Institute
All rights reserved. Proprietary and confidential.
```

And for Javadoc `@author` tags:

```
@author Jean-Baptiste Heyberger : jean-baptiste.heyberger@supergrid-institute.com
```

## Relationship with powsybl-simu-emt

This is an overlay on powsybl-simu-emt (MPL-2.0, https://github.com/JB-H/powsybl-simu-EMT), used as a library.
Never copy its code here: what is missing upstream is proposed there as a pull request (with upstream's own header),
and used here once released or installed locally (`mvn install` in the upstream checkout).

## Tests

`mvn test` runs what needs neither PSCAD nor EMTP. `mvn test -Ppscad` also runs the tests tagged `pscad`, which drive the real
PSCAD 5.1 Professional through `mhi.pscad` (licence, Intel Fortran and the Windows SDK required). `mvn test -Pemtp` also runs the
tests tagged `emtp`, which run EMTP 4.6's solver `emtpopt.exe` (licensed EMTP install required); `-Ppscad,emtp` runs both.
Those two profiles run three test JVMs side by side, each in its own folder `target/fork-<n>` - a run's files under
`target/fork-<n>/target/...` (`-Dsimuemt.plus.tests.forks=N` for another count); plain `mvn test` keeps one, in the project's folder.

## EMTP

The EMTP backend (`com.supergrid.simuemt.emtp`) lives here only: nothing of it goes to powsybl-simu-emt for now, for licence
reasons. Keep it self-contained, on upstream's public API only, so that it can be moved upstream later.
