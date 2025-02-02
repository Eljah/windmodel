package com.example.laminarflow;

import edu.uta.futureye.algebra.SparseBlockMatrix;
import edu.uta.futureye.algebra.SparseBlockVector;
import edu.uta.futureye.algebra.SparseVectorHashMap;
import edu.uta.futureye.algebra.intf.SparseVector;
import edu.uta.futureye.algebra.solver.SchurComplementStokesSolver;
import edu.uta.futureye.core.Mesh;
import edu.uta.futureye.core.NodeType;
import edu.uta.futureye.function.FMath;
import edu.uta.futureye.function.MultiVarFunc;
import edu.uta.futureye.function.Variable;
import edu.uta.futureye.function.basic.FC;
import edu.uta.futureye.function.basic.SpaceVectorFunction;
import edu.uta.futureye.function.intf.MathFunc;
import edu.uta.futureye.function.intf.VecMathFunc;
import edu.uta.futureye.io.MeshReader;
import edu.uta.futureye.lib.assembler.AssemblerVector;
import edu.uta.futureye.lib.element.FETrilinearV_ConstantP;
import edu.uta.futureye.lib.element.FiniteElementType;
import edu.uta.futureye.lib.weakform.WeakFormNavierStokes3D;
import edu.uta.futureye.tutorial.Tools;
import edu.uta.futureye.util.container.ElementList;

import java.util.HashMap;

public class T12NavierStokesBox3D {
    protected String outputFolder = "NavierStokesBox3D";
    protected String file = "grids/stokes_cavity3d2";

    protected Mesh mesh = null;
    protected WeakFormNavierStokes3D weakForm = new WeakFormNavierStokes3D();
    protected AssemblerVector assembler = null;
    protected VecMathFunc diri = null;
    protected VecMathFunc U = new SpaceVectorFunction(3);

    protected double dt = 0.02;
    protected double nu = 0.001;
    protected double cylinderRadius = 0.2;
    protected double cylinderCenterX = 0.5;
    protected double cylinderCenterY = 0.5;

    FiniteElementType fe = null;
    int maxNonlinearIter = 30;
    double nonlinearError = 1e-2;
    int maxTimeStep = 1000;

    public void init() {
        MeshReader reader = new MeshReader(file + ".grd");
        mesh = reader.read3DMesh();
        mesh.computeNodeBelongsToElements();
        mesh.computeGlobalEdge();

        ElementList eList = mesh.getElementList();
        fe = new FETrilinearV_ConstantP();
        fe.initDOFIndexGenerator(mesh);
        for (int i = 1; i <= eList.size(); i++) {
            fe.assignTo(eList.at(i));
        }

        diri = new SpaceVectorFunction(4);
        diri.set(1, new MultiVarFunc("x", "y", "z") {
            @Override
            public double apply(Variable v) {
                double x = v.get("x");
                double y = v.get("y");
                if (Math.sqrt((x - cylinderCenterX) * (x - cylinderCenterX) +
                        (y - cylinderCenterY) * (y - cylinderCenterY)) < cylinderRadius) {
                    return 0.0;
                }
                return 1.0;
            }

            @Override
            public double apply(double... args) {
                double x = args[0];
                double y = args[1];
                if (Math.sqrt((x - cylinderCenterX) * (x - cylinderCenterX) +
                        (y - cylinderCenterY) * (y - cylinderCenterY)) < cylinderRadius) {
                    return 0.0;
                }
                return 1.0;
            }
        });
        diri.set(2, FMath.C0);
        diri.set(3, FMath.C0);
        diri.set(4, FMath.C0);
    }

    public SparseBlockVector nonlinearIter(int time, int iter, SpaceVectorFunction uk) {
        weakForm.setF(new SpaceVectorFunction(FMath.C0, FMath.C0, FMath.C0));
        weakForm.setParam(FC.c(nu), U, FC.c(1.0 / dt));

        assembler = new AssemblerVector(mesh, weakForm, fe);
        assembler.assemble();
        SparseBlockMatrix stiff = assembler.getStiffnessMatrix();
        SparseBlockVector load = assembler.getLoadVector();
        assembler.imposeDirichletCondition(diri);

        SchurComplementStokesSolver solver = new SchurComplementStokesSolver(stiff, load);
        return solver.solve3D();
    }

    public void run(int startTimeStep, int testCaseNo, boolean bSteady) {
        init();

        U.set(1, FMath.C0);
        U.set(2, FMath.C0);
        U.set(3, FMath.C0);

        SparseBlockVector u = null;
        SpaceVectorFunction uk = new SpaceVectorFunction(3);

        for (int time = startTimeStep + 1; time < maxTimeStep; time++) {
            System.out.println(">>>>>>>>>>>>>>>>>>time=" + time);

            uk.set(1, U.get(1));
            uk.set(2, U.get(2));
            uk.set(3, U.get(3));

            for (int iter = 0; iter < maxNonlinearIter; iter++) {
                u = nonlinearIter(time, iter, uk);

                U.set(1, new SpaceVectorFunction(u.getBlock(1)));
                U.set(2, new SpaceVectorFunction(u.getBlock(2)));
                U.set(3, new SpaceVectorFunction(u.getBlock(3)));

                System.out.println("Iter=" + iter + " Error Norm2 = " + u.getBlock(1).norm2());

                if (u.getBlock(1).norm2() < nonlinearError) {
                    Tools.plotVector(mesh, outputFolder, file + "_uvw_final_t" + time + ".dat", u.getBlock(1), u.getBlock(2), u.getBlock(3));
                    break;
                }
            }
        }
    }

    public static void main(String[] args) {
        T11NavierStokesBox3D NSB = new T11NavierStokesBox3D();
        int startTimeStep = 0;
        if (args.length >= 1) {
            startTimeStep = Integer.parseInt(args[0]);
        }
        NSB.run(startTimeStep, 3, false);
    }
}
