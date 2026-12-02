package dev.gist.checkin

import android.content.Context

/**
 * [context]'s profile's folder in the Gist folder ([GistFolder], in the core): found on the
 * phone's storage ([GistRoot]), opened by path or through the folder picker ([LinkFolder.open]).
 */
fun GistFolder(context: Context, openFolder: (String) -> LinkFolder = { LinkFolder.open(context, it) }): GistFolder =
    GistFolder(
        Db.get(context).core, Profiles.of(context), { GistRoot.dir(context)?.path },
        { Profiles.all(context).associate { it.id to it.name } }, openFolder, { GistRoot.pathOfTree(it) },
    )
