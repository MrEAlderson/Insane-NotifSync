package android.content;

import dev.rikka.tools.refine.RefineAs;

@RefineAs(Context.class)
public abstract class ContextHidden {

    public abstract int getUserId();
}
